package com.xpanmode.app.prototype

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraConstrainedHighSpeedCaptureSession
import android.hardware.camera2.CaptureResult
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Build
import android.os.Handler
import android.util.Range
import android.util.Size
import android.view.Surface
import java.util.concurrent.Executor

/**
 * Owns a Camera2 recording session with two outputs:
 * 1) the app's preview Surface;
 * 2) the MediaCodec encoder input Surface.
 *
 * It intentionally does not own or release either Surface, CameraDevice,
 * MediaCodec, or MediaMuxer. The caller owns their lifetimes.
 *
 * This session supplies timestamped Camera2 frames to the H.264 encoder and
 * exposes the first frame timestamp for AAC clock alignment. JPEG/RAW outputs
 * are excluded; the photo session is restored after recording is finalized.
 */
class CameraVideoSession(
    private val cameraDevice: CameraDevice,
    private val characteristics: CameraCharacteristics,
    private val previewSurface: Surface,
    private val encoderSurface: Surface,
    private val fpsRange: Range<Int>?,
    private val cameraHandler: Handler,
    private val callbackExecutor: Executor,
    private val originalCameraController: Any? = null,
    private val physicalCameraId: String? = null,
    private val highSpeed: Boolean = false,
    private val highSpeedSize: Size? = null,
    private val stabilizationEnabled: Boolean = false,
    private val targetFps: Int = fpsRange?.upper ?: 60,
    private val onBeforeRepeating: (() -> Unit)? = null,
    private val onFirstFrameTimestampNs: ((Long) -> Unit)? = null
) {
    interface Listener {
        fun onStarted()
        fun onStats(stats: CameraPreviewFpsMonitor.Stats)
        fun onFrameFailure(reason: Int) {}
        fun onStabilizationState(enabled: Boolean?) {}
        fun onFlashState(state: Int?) {}
        fun onError(message: String, cause: Throwable? = null)
    }

    private val cameraExecutor = Executor { command ->
        cameraHandler.post(command)
    }
    private val fpsMonitor = CameraPreviewFpsMonitor(targetFps = targetFps)

    @Volatile
    private var captureSession: CameraCaptureSession? = null
    private var listener: Listener? = null
    private var repeatingSequenceId = -1
    private var repeatingStarted = false
    private var firstFrameTimestampReported = false
    private var stopCompletion: (() -> Unit)? = null
    private var stopTimeoutRunnable: Runnable? = null
    private val closeCallbacks = mutableListOf<() -> Unit>()
    private val startGate = CameraSessionStartGate()
    private var configurationPending = false
    private var isStopping = false
    private var lastReportedStabilization: Boolean? = null
    private var lastReportedFlashState: Int? = null

    private val eisSupported: Boolean
        get() = characteristics.get(
            CameraCharacteristics.CONTROL_AVAILABLE_VIDEO_STABILIZATION_MODES
        )?.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON) == true

    fun start(listener: Listener) {
        cameraHandler.post {
            if (captureSession != null || !startGate.tryStart()) {
                val message = if (startGate.isClosing()) {
                    "Recording camera session was closed before startup."
                } else {
                    "Recording camera session has already been started."
                }
                dispatchError(listener, message)
                return@post
            }
            this.listener = listener
            fpsMonitor.reset()

            try {
                require(previewSurface.isValid) { "Preview Surface is invalid." }
                require(encoderSurface.isValid) { "Encoder Surface is invalid." }

                val stateCallback = object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        configurationPending = false
                        captureSession = session
                        if (startGate.isClosing()) {
                            try { session.close() } catch (_: Exception) {
                                captureSession = null
                                finishCloseCallbacks()
                            }
                            return
                        }
                        startRepeating(session)
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        configurationPending = false
                        captureSession = session
                        dispatchError(
                            listener,
                            if (highSpeed) "Camera2 could not configure the constrained high-speed recording session."
                            else "Camera2 could not configure Preview + Encoder outputs."
                        )
                        try {
                            session.close()
                        } catch (_: Exception) {
                            if (captureSession === session) captureSession = null
                            if (startGate.isClosing()) finishCloseCallbacks()
                        }
                    }

                    override fun onClosed(session: CameraCaptureSession) {
                        if (captureSession === session) captureSession = null
                        val unexpectedClose = repeatingStarted && !isStopping && !startGate.isClosing()
                        repeatingStarted = false
                        if (isStopping) finishStopCallback()
                        if (startGate.isClosing()) finishCloseCallbacks()
                        if (unexpectedClose) {
                            dispatchError(listener, "The recording camera session closed unexpectedly.")
                        }
                    }
                }

                configurationPending = true
                if (highSpeed) {
                    require(highSpeedSize != null) { "High-speed session requires a supported video size." }
                    cameraDevice.createConstrainedHighSpeedCaptureSession(
                        listOf(previewSurface, encoderSurface),
                        stateCallback,
                        cameraHandler
                    )
                } else {
                    val outputs = listOf(outputConfiguration(previewSurface), outputConfiguration(encoderSurface))
                    val config = SessionConfiguration(
                        SessionConfiguration.SESSION_REGULAR,
                        outputs,
                        cameraExecutor,
                        stateCallback
                    )
                    applySessionParameters(config)
                    cameraDevice.createCaptureSession(config)
                }
            } catch (t: Throwable) {
                configurationPending = false
                dispatchError(listener, "Unable to create recording camera session.", t)
                if (startGate.isClosing()) finishCloseCallbacks()
            }
        }
    }

    private fun outputConfiguration(surface: Surface): OutputConfiguration {
        return OutputConfiguration(surface).also { output ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val source = characteristics.get(
                    CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE
                ) ?: CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN
                val timestampBase = if (
                    source == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
                ) {
                    OutputConfiguration.TIMESTAMP_BASE_SENSOR
                } else {
                    OutputConfiguration.TIMESTAMP_BASE_MONOTONIC
                }
                output.setTimestampBase(timestampBase)
            }
            physicalCameraId?.let { id ->
                output.setPhysicalCameraId(id)
            }
        }
    }

    private fun applySessionParameters(config: SessionConfiguration) {
        val keys = try { characteristics.getAvailableSessionKeys() } catch (_: Throwable) { null } ?: emptyList()
        val builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
        var changed = false
        fpsRange?.let { range ->
            if (keys.contains(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE)) {
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
                changed = true
            }
        }
        if (keys.contains(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE)) {
            val mode = if (stabilizationEnabled && eisSupported)
                CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
            else CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
            builder.set(CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE, mode)
            changed = true
        }
        if (changed) config.setSessionParameters(builder.build())
    }

    private fun buildRecordingRequest(preferContinuousVideoAf: Boolean = true): CaptureRequest.Builder {
        val builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_RECORD)
        builder.addTarget(previewSurface)
        builder.addTarget(encoderSurface)
        builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
        builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
        builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)

        fpsRange?.let { range ->
            val advertised = if (highSpeed) {
                val map = characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
                highSpeedSize != null && map != null && runCatching {
                    map.getHighSpeedVideoFpsRangesFor(highSpeedSize).contains(range)
                }.getOrDefault(false)
            } else {
                characteristics.get(CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES)
                    ?.contains(range) == true
            }
            require(advertised) { "Requested FPS range " + range + " is not advertised." }
            if (!highSpeed && targetFps >= 60) {
                require(range.lower == targetFps && range.upper == targetFps) {
                    "60fps video requires an exact fixed 60-60 FPS range; received " + range + "."
                }
            } else if (!highSpeed) {
                require(range.lower <= targetFps && range.upper == targetFps) {
                    "30fps video requires an FPS range capped at 30; received " + range + "."
                }
            }
            builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
        }

        val eisOn = stabilizationEnabled && eisSupported && !highSpeed
        builder.set(
            CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE,
            if (eisOn) CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON
            else CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_OFF
        )

        if (originalCameraController != null && !highSpeed) {
            applyOriginalCameraControllerState(builder, preferContinuousVideoAf)
        } else {
            val afModes = characteristics.get(
                CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES
            ) ?: IntArray(0)
            when {
                afModes.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO) ->
                    builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
                afModes.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE) ->
                    builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE)
                afModes.contains(CameraMetadata.CONTROL_AF_MODE_AUTO) ->
                    builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
            }
        }
        return builder
    }

    /**
     * Reuses the exact camera-state mapping already implemented by Hassle Kam 6.2.
     * Invoked on cameraHandler, matching the original CameraController threading model.
     */
    private fun applyOriginalCameraControllerState(
        builder: CaptureRequest.Builder,
        preferContinuousVideoAf: Boolean
    ) {
        val controller = originalCameraController ?: return
        try {
            val builderClass = CaptureRequest.Builder::class.java
            controller.javaClass.getDeclaredMethod("applyCommon", builderClass)
                .apply { isAccessible = true }
                .invoke(controller, builder)
            controller.javaClass.getDeclaredMethod("applyZoom", builderClass)
                .apply { isAccessible = true }
                .invoke(controller, builder)

            // Photo AUTO is a one-shot flash pulse, never a continuous video light.
            // Only original mode 2 maps to a persistent Torch request while recording.
            val flashMode = (controller.javaClass.getMethod("getFlashMode").invoke(controller) as? Number)
                ?.toInt() ?: VideoControlPolicy.FLASH_OFF
            val flashAvailable = characteristics.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            val torchOn = VideoControlPolicy.shouldEnableTorch(flashMode, flashAvailable)
            builder.set(
                CaptureRequest.FLASH_MODE,
                if (torchOn) CaptureRequest.FLASH_MODE_TORCH else CaptureRequest.FLASH_MODE_OFF
            )

            // Preserve manual focus (AF OFF); otherwise prefer continuous-video AF.
            val currentAfMode = builder.get(CaptureRequest.CONTROL_AF_MODE)
            val afModes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                ?: IntArray(0)
            if (preferContinuousVideoAf &&
                currentAfMode != CameraMetadata.CONTROL_AF_MODE_OFF &&
                afModes.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO)
            ) {
                builder.set(
                    CaptureRequest.CONTROL_AF_MODE,
                    CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_VIDEO
                )
            }
        } catch (t: Throwable) {
            throw IllegalStateException(
                "Unable to mirror the original Hassle Kam controls into the video request.",
                t.cause ?: t
            )
        }
    }

    /**
     * Replays the original UI's most recent AF/AE regions with a one-shot
     * AF_TRIGGER_START against the active video outputs. The original focusAt()
     * has already queued its state update on cameraHandler before this hook runs.
     */
    fun triggerOriginalTapFocus() {
        cameraHandler.post {
            if (highSpeed || originalCameraController == null || isStopping || startGate.isClosing()) {
                return@post
            }
            val session = captureSession ?: return@post
            if (!repeatingStarted) return@post
            try {
                val modes = characteristics.get(CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES)
                    ?: IntArray(0)
                if (!modes.contains(CameraMetadata.CONTROL_AF_MODE_AUTO)) return@post
                val builder = buildRecordingRequest(preferContinuousVideoAf = false)
                val current = builder.get(CaptureRequest.CONTROL_AF_MODE)
                if (current == CameraMetadata.CONTROL_AF_MODE_OFF) return@post
                builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                builder.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_START)
                session.capture(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        cameraHandler.post {
                            if (!isStopping && !startGate.isClosing()) {
                                runCatching {
                                    val idle = buildRecordingRequest()
                                    idle.set(CaptureRequest.CONTROL_AF_TRIGGER, CameraMetadata.CONTROL_AF_TRIGGER_IDLE)
                                    this@CameraVideoSession.captureSession?.setRepeatingRequest(
                                        idle.build(), captureCallback, cameraHandler
                                    )
                                }.onFailure {
                                    dispatchError(listener, "Unable to restore the repeating video focus request.", it)
                                }
                            }
                        }
                    }
                }, cameraHandler)
            } catch (t: Throwable) {
                dispatchError(listener, "Unable to trigger tap-to-focus during recording.", t)
            }
        }
    }

    /** Update the running session without recreating it or releasing its surfaces. */
    fun updateOriginalControls() {
        cameraHandler.post {
            if (highSpeed || originalCameraController == null || isStopping || startGate.isClosing()) {
                return@post
            }
            val session = captureSession ?: return@post
            if (!repeatingStarted) return@post
            try {
                repeatingSequenceId = session.setRepeatingRequest(
                    buildRecordingRequest().build(),
                    captureCallback,
                    cameraHandler
                )
            } catch (t: Throwable) {
                dispatchError(listener, "Unable to update the active recording controls.", t)
            }
        }
    }

    private fun startRepeating(session: CameraCaptureSession) {
        try {
            val builder = buildRecordingRequest()
            // Start microphone input immediately before the first camera frame is scheduled.
            onBeforeRepeating?.invoke()
            val recordRequest = builder.build()
            repeatingSequenceId = if (highSpeed) {
                val constrained = session as? CameraConstrainedHighSpeedCaptureSession
                    ?: throw IllegalStateException("Camera2 did not return a constrained high-speed capture session.")
                constrained.setRepeatingBurst(
                    constrained.createHighSpeedRequestList(recordRequest),
                    captureCallback,
                    cameraHandler
                )
            } else {
                session.setRepeatingRequest(recordRequest, captureCallback, cameraHandler)
            }
            repeatingStarted = true
            callbackExecutor.execute { listener?.onStarted() }
        } catch (t: Throwable) {
            dispatchError(listener, "Unable to start Camera2 recording preview.", t)
        }
    }

    private val captureCallback = object : CameraCaptureSession.CaptureCallback() {
        override fun onCaptureStarted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            timestamp: Long,
            frameNumber: Long
        ) {
            if (!firstFrameTimestampReported) {
                firstFrameTimestampReported = true
                onFirstFrameTimestampNs?.invoke(timestamp)
            }
        }

        override fun onCaptureCompleted(
            session: CameraCaptureSession,
            request: CaptureRequest,
            result: TotalCaptureResult
        ) {
            val actualEis = result.get(CaptureResult.CONTROL_VIDEO_STABILIZATION_MODE)
                ?.let { it == CaptureRequest.CONTROL_VIDEO_STABILIZATION_MODE_ON }
            if (actualEis != lastReportedStabilization) {
                lastReportedStabilization = actualEis
                listener?.let { target ->
                    callbackExecutor.execute { target.onStabilizationState(actualEis) }
                }
            }
            val flashState = result.get(CaptureResult.FLASH_STATE)
            if (flashState != lastReportedFlashState) {
                lastReportedFlashState = flashState
                val target = listener
                if (target != null) callbackExecutor.execute { target.onFlashState(flashState) }
            }
            fpsMonitor.onCaptureResult(result)?.let { stats ->
                val target = listener ?: return
                callbackExecutor.execute { target.onStats(stats) }
            }
        }

        override fun onCaptureFailed(
            session: CameraCaptureSession,
            request: CaptureRequest,
            failure: CaptureFailure
        ) {
            val target = listener ?: return
            callbackExecutor.execute { target.onFrameFailure(failure.reason) }
        }

        override fun onCaptureSequenceCompleted(
            session: CameraCaptureSession,
            sequenceId: Int,
            frameNumber: Long
        ) {
            if (sequenceId == repeatingSequenceId && isStopping) {
                finishStopCallback()
            }
        }

        override fun onCaptureSequenceAborted(
            session: CameraCaptureSession,
            sequenceId: Int
        ) {
            if (sequenceId == repeatingSequenceId && isStopping) {
                finishStopCallback()
            } else if (sequenceId == repeatingSequenceId) {
                dispatchError(listener, "The repeating recording request was aborted unexpectedly.")
            }
        }
    }

    /**
     * Stops scheduling more camera frames. The completion callback is invoked
     * after Camera2 reports the repeating sequence completed or aborted.
     *
     * The caller should then call VideoRecorder.stop() to signal encoder EOS
     * and drain the final encoded samples before releasing the session.
     */
    fun stopRepeating(onStopped: () -> Unit) {
        cameraHandler.post {
            val session = captureSession
            if (stopCompletion != null) {
                dispatchError(listener, "A stop operation is already pending.")
                return@post
            }
            if (session == null) {
                if (!configurationPending) callbackExecutor.execute(onStopped)
                else dispatchError(listener, "Cannot stop before the recording session is configured.")
                return@post
            }
            if (isStopping) {
                callbackExecutor.execute(onStopped)
                return@post
            }

            isStopping = true
            stopCompletion = onStopped
            stopTimeoutRunnable = Runnable {
                if (stopCompletion != null) {
                    dispatchError(
                        listener,
                        "Camera2 did not complete the repeating sequence in time; closing the session."
                    )
                    try {
                        session.close()
                    } catch (_: Exception) {
                        if (captureSession === session) captureSession = null
                        finishStopCallback()
                        if (startGate.isClosing()) finishCloseCallbacks()
                    }
                }
            }.also { cameraHandler.postDelayed(it, STOP_SEQUENCE_TIMEOUT_MS) }

            try {
                session.stopRepeating()
                if (repeatingSequenceId < 0) finishStopCallback()
            } catch (t: Throwable) {
                dispatchError(listener, "Unable to stop repeating camera requests; closing the session as a fallback.", t)
                try {
                    // Closing the session is the safe fallback: it prevents new
                    // camera buffers reaching the encoder Surface. onClosed()
                    // completes the pending stop callback.
                    session.close()
                } catch (_: Exception) {
                    captureSession = null
                    finishStopCallback()
                    if (startGate.isClosing()) finishCloseCallbacks()
                }
            }
        }
    }

    private fun finishStopCallback() {
        stopTimeoutRunnable?.let(cameraHandler::removeCallbacks)
        stopTimeoutRunnable = null
        val callback = stopCompletion ?: return
        stopCompletion = null
        callbackExecutor.execute(callback)
    }

    fun close(onClosed: () -> Unit = {}) {
        cameraHandler.post {
            if (startGate.isClosed()) {
                callbackExecutor.execute(onClosed)
                return@post
            }

            closeCallbacks += onClosed
            if (!startGate.requestClose()) return@post

            // Closing the CameraCaptureSession itself cancels repeating work
            // and is also safe when a repeating sequence already aborted.
            // Waiting for another stopRepeating sequence callback here could
            // otherwise leave error cleanup waiting forever.
            if (configurationPending) return@post

            val session = captureSession
            if (session == null) {
                finishCloseCallbacks()
                return@post
            }

            try {
                session.close()
            } catch (t: Throwable) {
                dispatchError(
                    listener,
                    "Unable to close the recording camera session.",
                    t
                )
                if (captureSession === session) captureSession = null
                if (isStopping) finishStopCallback()
                finishCloseCallbacks()
            }
        }
    }

    private fun finishCloseCallbacks() {
        if (!startGate.markClosed()) return
        val callbacks = closeCallbacks.toList()
        closeCallbacks.clear()
        callbacks.forEach { callback ->
            callbackExecutor.execute(callback)
        }
    }

    private companion object {
        const val STOP_SEQUENCE_TIMEOUT_MS = 3_000L
    }

    private fun dispatchError(
        target: Listener?,
        message: String,
        cause: Throwable? = null
    ) {
        if (target == null) return
        callbackExecutor.execute { target.onError(message, cause) }
    }
}
