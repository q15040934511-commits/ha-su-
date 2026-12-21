package com.xpanmode.app.prototype

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CameraDevice
import android.os.Handler
import android.util.Range
import android.view.Surface
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.Executors

/**
 * Coordinates the end-to-end H.264 + AAC recording path:
 *
 * VideoRecorder.prepare() -> start muxer drain -> start AAC input ->
 * CameraVideoSession.start() -> stop Camera2 -> AAC/video EOS -> MP4 file.
 *
 * The caller closes the photo CameraCaptureSession before starting this
 * controller and recreates the photo session after onSaved().
 */
class VideoRecordingController(
    private val context: Context,
    private val cameraDevice: CameraDevice,
    private val characteristics: CameraCharacteristics,
    private val previewSurface: Surface,
    private val cameraHandler: Handler,
    private val callbackExecutor: Executor,
    private val fpsRange: Range<Int>?,
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val bitRate: Int,
    private val orientationHint: Int = 0,
    private val physicalCameraId: String? = null,
    private val originalCameraController: Any? = null,
    private val highSpeed: Boolean = false,
    private val stabilizationEnabled: Boolean = false
) {
    enum class State {
        IDLE,
        PREPARING,
        RECORDING,
        STOPPING,
        ERROR
    }

    interface Listener {
        fun onStateChanged(state: State)
        fun onStats(stats: CameraPreviewFpsMonitor.Stats)
        fun onFrameFailure(reason: Int) {}
        fun onStabilizationState(enabled: Boolean?) {}
        fun onFlashState(state: Int?) {}
        fun onSaved(file: File)
        fun onError(message: String, cause: Throwable? = null)
    }

    private val lock = Any()
    private val worker = Executors.newSingleThreadExecutor()

    @Volatile
    var state: State = State.IDLE
        private set

    private var listener: Listener? = null
    private var recorder: VideoRecorder? = null
    private var cameraSession: CameraVideoSession? = null
    private var outputFile: File? = null
    private var cleanupStarted = false
    private var disposed = false

    @Volatile
    var lastEncodedVideoStats: VideoRecorder.EncodedVideoStats? = null
        private set

    @Volatile
    var lastFileVideoStats: VideoFileVerifier.Result? = null
        private set

    /**
     * Returns false when another recording operation is already active.
     * The output file is a private temporary file; publish it to MediaStore
     * only after onSaved() confirms that muxing completed successfully.
     */
    fun start(file: File, listener: Listener): Boolean {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            callbackExecutor.execute {
                listener.onError(
                    "Microphone permission is required for AAC audio recording.",
                    SecurityException("RECORD_AUDIO permission has not been granted.")
                )
            }
            return false
        }
        // Never let a failed prepare() cleanup delete a pre-existing user file.
        if (file.exists()) return false
        synchronized(lock) {
            if (disposed || state != State.IDLE) return false
            state = State.PREPARING
            this.listener = listener
            outputFile = file
            cleanupStarted = false
            lastEncodedVideoStats = null
            lastFileVideoStats = null
        }
        notifyState(State.PREPARING)

        worker.execute {
            try {
                val videoRecorder = VideoRecorder(
                    context = context,
                    outputFile = file,
                    width = width,
                    height = height,
                    fps = fps,
                    bitRate = bitRate,
                    orientationHint = orientationHint,
                    cameraTimestampSource = characteristics.get(
                        CameraCharacteristics.SENSOR_INFO_TIMESTAMP_SOURCE
                    ) ?: CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN,
                    onAudioError = { error ->
                        fail("Microphone/AAC capture failed.", error)
                    }
                )
                val encoderSurface = videoRecorder.prepare()

                val rejectedBeforeSession = synchronized(lock) {
                    if (state != State.PREPARING || disposed) {
                        true
                    } else {
                        // Register the prepared codec before constructing the
                        // Camera2 session so any constructor/configuration error
                        // can still find and release the encoder.
                        recorder = videoRecorder
                        false
                    }
                }
                if (rejectedBeforeSession) {
                    videoRecorder.abort()
                    return@execute
                }

                val sessionProbe = CameraSessionSupportProbe.check(
                    cameraDevice = cameraDevice,
                    characteristics = characteristics,
                    surfaces = listOf(previewSurface, encoderSurface),
                    fpsRange = fpsRange,
                    physicalCameraId = physicalCameraId,
                    template = CameraDevice.TEMPLATE_RECORD
                )
                if (sessionProbe.supported == false) {
                    throw java.io.IOException(
                        "Camera2 不支持当前预览 + 编码器输出组合：" + sessionProbe.message
                    )
                }

                val videoSession = CameraVideoSession(
                    cameraDevice = cameraDevice,
                    characteristics = characteristics,
                    previewSurface = previewSurface,
                    encoderSurface = encoderSurface,
                    fpsRange = fpsRange,
                    cameraHandler = cameraHandler,
                    callbackExecutor = callbackExecutor,
                    originalCameraController = originalCameraController,
                    physicalCameraId = physicalCameraId,
                    highSpeed = highSpeed,
                    highSpeedSize = if (highSpeed) android.util.Size(width, height) else null,
                    stabilizationEnabled = stabilizationEnabled,
                    targetFps = fps,
                    onBeforeRepeating = {
                        videoRecorder.startAudioCapture()
                    },
                    onFirstFrameTimestampNs = videoRecorder::setFirstCameraCaptureTimestampNs
                )

                val rejectedAfterSession = synchronized(lock) {
                    if (state != State.PREPARING || disposed) {
                        true
                    } else {
                        cameraSession = videoSession
                        false
                    }
                }
                if (rejectedAfterSession) {
                    // The Camera2 session must release its encoder Surface
                    // before the recorder is allowed to release that Surface.
                    videoSession.close {
                        worker.execute {
                            try { videoRecorder.abort() } catch (_: Exception) {}
                        }
                    }
                    return@execute
                }
                val sessionListener = object : CameraVideoSession.Listener {
                    override fun onStarted() {
                        val changed = synchronized(lock) {
                            if (state != State.PREPARING) false
                            else {
                                state = State.RECORDING
                                true
                            }
                        }
                        if (changed) notifyState(State.RECORDING)
                    }

                    override fun onStats(stats: CameraPreviewFpsMonitor.Stats) {
                        val target = synchronized(lock) {
                            if (state == State.RECORDING) listener else null
                        } ?: return
                        callbackExecutor.execute { target.onStats(stats) }
                    }

                    override fun onFrameFailure(reason: Int) {
                        val target = synchronized(lock) {
                            if (state == State.RECORDING) listener else null
                        } ?: return
                        callbackExecutor.execute { target.onFrameFailure(reason) }
                    }

                    override fun onStabilizationState(enabled: Boolean?) {
                        val target = synchronized(lock) { listener } ?: return
                        callbackExecutor.execute { target.onStabilizationState(enabled) }
                    }

                    override fun onFlashState(state: Int?) {
                        val target = synchronized(lock) { listener } ?: return
                        callbackExecutor.execute { target.onFlashState(state) }
                    }

                    override fun onError(message: String, cause: Throwable?) {
                        fail(message, cause)
                    }
                }

                // Starting the muxer worker and queueing Camera2 startup happen
                // under the same lock used by fail()/cancel(). Therefore a
                // cancellation cannot slip between the state check and the
                // actual start request. CameraVideoSession has its own Handler-
                // serialized gate as a second line of defence.
                val startAccepted = synchronized(lock) {
                    if (state != State.PREPARING || disposed ||
                        recorder !== videoRecorder || cameraSession !== videoSession
                    ) {
                        false
                    } else {
                        videoRecorder.start()
                        videoSession.start(sessionListener)
                        true
                    }
                }
                if (!startAccepted) return@execute
            } catch (t: Throwable) {
                fail("Unable to start video recording.", t)
            }
        }
        return true
    }

    /** Replays the original tap-focus region on the active recording session. */
    fun triggerOriginalTapFocus() {
        val session = synchronized(lock) {
            if (state == State.RECORDING) cameraSession else null
        } ?: return
        session.triggerOriginalTapFocus()
    }

    /** Forward original UI control changes to the active recording Camera2 request. */
    fun updateOriginalControls() {
        val session = synchronized(lock) {
            if (state == State.RECORDING) cameraSession else null
        } ?: return
        session.updateOriginalControls()
    }

    /**
     * Stops the Camera2 repeating sequence first, then signals encoder EOS,
     * drains the remaining encoded samples, finalizes MP4 and returns the file.
     */
    fun stop(): Boolean {
        val (session, activeRecorder) = synchronized(lock) {
            if (state != State.RECORDING) return false
            val currentSession = cameraSession ?: return false
            val currentRecorder = recorder ?: return false
            state = State.STOPPING
            currentSession to currentRecorder
        }
        notifyState(State.STOPPING)

        session.stopRepeating {
            worker.execute {
                try {
                    val saved = activeRecorder.stop()
                    lastEncodedVideoStats = activeRecorder.getEncodedVideoStats()
                    lastFileVideoStats = try {
                        VideoFileVerifier.inspect(saved)
                    } catch (_: Throwable) {
                        null
                    }
                    session.close {
                        worker.execute {
                            try {
                                // The Camera2 session no longer references
                                // the encoder Surface. It is now safe to release.
                                activeRecorder.releaseAfterSessionClosed()
                                val target = synchronized(lock) {
                                    recorder = null
                                    cameraSession = null
                                    outputFile = null
                                    state = State.IDLE
                                    cleanupStarted = false
                                    listener
                                }
                                notifyState(State.IDLE)
                                if (target != null) {
                                    callbackExecutor.execute { target.onSaved(saved) }
                                }
                            } catch (t: Throwable) {
                                try { activeRecorder.abort() } catch (_: Exception) {}
                                saved.delete()
                                val target = synchronized(lock) {
                                    recorder = null
                                    cameraSession = null
                                    outputFile = null
                                    state = State.IDLE
                                    cleanupStarted = false
                                    listener
                                }
                                notifyState(State.IDLE)
                                if (target != null) {
                                    callbackExecutor.execute {
                                        target.onError(
                                            "Unable to release the encoder after closing the Camera2 session.",
                                            t
                                        )
                                    }
                                }
                            }
                        }
                    }
                } catch (t: Throwable) {
                    fail("Unable to finalize the MP4 recording.", t, allowStopping = true)
                }
            }
        }
        return true
    }

    /**
     * Retries cleanup only when a previous abort failed and the controller
     * still owns the encoder resources. It never discards that ownership.
     */
    fun retryCleanup(): Boolean {
        val canRetry = synchronized(lock) {
            state == State.ERROR && !cleanupStarted && !disposed && recorder != null
        }
        if (!canRetry) return false
        fail(
            "Retrying cleanup after a previous encoder-resource release failure.",
            IllegalStateException("Explicit cleanup retry."),
            allowStopping = true
        )
        return true
    }

    /**
     * Cancels an in-progress recording and discards its temporary output.
     *
     * This is intended for camera disconnects, host shutdown, or a failed
     * lifecycle transition. If stop() is already finalizing the MP4, the
     * normal stop path is allowed to finish instead.
     */
    fun cancel(): Boolean {
        val canCancel = synchronized(lock) {
            state == State.PREPARING || state == State.RECORDING || state == State.ERROR
        }
        if (!canCancel) return false
        fail(
            "Recording was cancelled because the camera lifecycle is closing.",
            IllegalStateException("Recording cancelled by the lifecycle coordinator."),
            allowStopping = false
        )
        return true
    }

    /**
     * Call only after a successful stop or after error cleanup has completed.
     * This shuts down the private worker used for codec and muxer operations.
     */
    fun dispose() {
        synchronized(lock) {
            if (state != State.IDLE) {
                throw IllegalStateException("Stop or clean up the active recording before dispose().")
            }
            if (disposed) return
            disposed = true
        }
        worker.shutdown()
    }

    private fun fail(
        message: String,
        cause: Throwable?,
        allowStopping: Boolean = false
    ) {
        val shouldClean = synchronized(lock) {
            if (cleanupStarted || state == State.IDLE || disposed ||
                (state == State.STOPPING && !allowStopping)
            ) {
                false
            } else {
                cleanupStarted = true
                state = State.ERROR
                true
            }
        }
        if (!shouldClean) return

        notifyState(State.ERROR)
        val (session, activeRecorder) = synchronized(lock) {
            cameraSession to recorder
        }

        val finishCleanup = {
            worker.execute {
                var cleanupFailure: Throwable? = null
                try {
                    activeRecorder?.abort()
                } catch (t: Throwable) {
                    cleanupFailure = t
                }

                val target = synchronized(lock) {
                    val currentListener = listener
                    // The close callback has fired before this cleanup task,
                    // so Camera2 no longer references the encoder Surface.
                    cameraSession = null
                    if (cleanupFailure == null) {
                        recorder = null
                        outputFile = null
                        state = State.IDLE
                    } else {
                        // Do not pretend cleanup succeeded and do not lose the
                        // only reference to codecs that may still be active.
                        state = State.ERROR
                    }
                    cleanupStarted = false
                    currentListener
                }

                if (cleanupFailure == null) {
                    notifyState(State.IDLE)
                    if (target != null) {
                        callbackExecutor.execute { target.onError(message, cause) }
                    }
                } else if (target != null) {
                    val combined = java.io.IOException(
                        "Encoder cleanup did not finish. Resource ownership was retained for retry.",
                        cleanupFailure
                    )
                    if (cause != null) combined.addSuppressed(cause)
                    callbackExecutor.execute {
                        target.onError(
                            "$message Cleanup is incomplete; recorder resources remain owned.",
                            combined
                        )
                    }
                }
            }
        }

        // Close the camera session before releasing its encoder Surface.
        if (session != null) {
            session.close { finishCleanup() }
        } else {
            finishCleanup()
        }
    }

    private fun notifyState(newState: State) {
        val target = synchronized(lock) { listener } ?: return
        callbackExecutor.execute { target.onStateChanged(newState) }
    }
}
