package com.xpanmode.app.prototype

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.TotalCaptureResult
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.os.Handler
import android.util.Range
import android.view.Surface
import java.util.concurrent.Executor

/**
 * Camera2 photo-mode session helper.
 *
 * Keeps the existing JPEG and optional RAW ImageReader outputs configured,
 * while the repeating request targets only the preview Surface. It applies
 * an advertised FPS range where available and reports measured camera cadence.
 *
 * This class does not own the CameraDevice or any Surface. The caller remains
 * responsible for still-capture requests, ImageReader listeners and saving.
 */
class CameraPhotoPreviewSession(
    private val cameraDevice: CameraDevice,
    private val characteristics: CameraCharacteristics,
    private val previewSurface: Surface,
    private val stillOutputSurfaces: List<Surface>,
    private val fpsRange: Range<Int>?,
    private val cameraHandler: Handler,
    private val callbackExecutor: Executor,
    private val physicalCameraId: String? = null,
    private val configureRequest: ((CaptureRequest.Builder) -> Unit)? = null,
    private val targetFps: Int = fpsRange?.upper ?: 60
) {
    interface Listener {
        fun onConfigured(session: CameraCaptureSession)
        fun onStats(stats: CameraPreviewFpsMonitor.Stats)
        fun onFrameFailure(reason: Int) {}
        fun onError(message: String, cause: Throwable? = null)
    }

    private val cameraExecutor = Executor { command -> cameraHandler.post(command) }
    private val fpsMonitor = CameraPreviewFpsMonitor(targetFps)
    @Volatile private var currentSession: CameraCaptureSession? = null
    private var started = false
    private var configurationPending = false
    private var closeRequested = false
    private var closeCompletion: (() -> Unit)? = null
    private var listener: Listener? = null

    fun start(listener: Listener) {
        cameraHandler.post {
            if (started || currentSession != null) {
                dispatchError(listener, "Photo preview session has already been started.")
                return@post
            }
            started = true
            this.listener = listener
            fpsMonitor.reset()

            try {
                require(previewSurface.isValid) { "Preview Surface is invalid." }
                require(stillOutputSurfaces.all { it.isValid }) {
                    "At least one still-capture Surface is invalid."
                }

                val allSurfaces = buildList {
                    add(previewSurface)
                    addAll(stillOutputSurfaces)
                }
                val outputs = allSurfaces.map { surface ->
                    OutputConfiguration(surface).also { output ->
                        physicalCameraId?.let { output.setPhysicalCameraId(it) }
                    }
                }

                val config = SessionConfiguration(
                    SessionConfiguration.SESSION_REGULAR,
                    outputs,
                    cameraExecutor,
                    object : CameraCaptureSession.StateCallback() {
                        override fun onConfigured(session: CameraCaptureSession) {
                            configurationPending = false
                            currentSession = session
                            if (closeRequested) {
                                try { session.close() } catch (_: Exception) {
                                    currentSession = null
                                    finishCloseCallback()
                                }
                                return
                            }
                            startPreviewRepeating(session, listener)
                        }

                        override fun onConfigureFailed(session: CameraCaptureSession) {
                            configurationPending = false
                            currentSession = session
                            dispatchError(
                                listener,
                                "Camera2 could not configure the photo preview output combination."
                            )
                            try {
                                session.close()
                            } catch (_: Exception) {
                                if (currentSession === session) currentSession = null
                                if (closeRequested) finishCloseCallback()
                            }
                        }

                        override fun onClosed(session: CameraCaptureSession) {
                            if (currentSession === session) currentSession = null
                            if (closeRequested) finishCloseCallback()
                        }
                    }
                )

                fpsRange?.let { range ->
                    val params = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
                    if (CameraFpsPolicy.applySessionFpsIfSupported(
                            characteristics, params, range
                        )
                    ) {
                        config.setSessionParameters(params.build())
                    }
                }

                configurationPending = true
                cameraDevice.createCaptureSession(config)
            } catch (t: Throwable) {
                configurationPending = false
                dispatchError(listener, "Unable to create photo preview session.", t)
                if (closeRequested) finishCloseCallback()
            }
        }
    }

    private fun startPreviewRepeating(
        session: CameraCaptureSession,
        target: Listener
    ) {
        try {
            val builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW)
            builder.addTarget(previewSurface)
            builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
            builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
            builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)

            fpsRange?.let { range ->
                val advertised = characteristics.get(
                    CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
                )?.contains(range) == true
                require(advertised) {
                    "Requested AE FPS range $range is not advertised by this camera."
                }
                builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, range)
            }

            val afModes = characteristics.get(
                CameraCharacteristics.CONTROL_AF_AVAILABLE_MODES
            ) ?: IntArray(0)
            when {
                afModes.contains(CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE) ->
                    builder.set(
                        CaptureRequest.CONTROL_AF_MODE,
                        CameraMetadata.CONTROL_AF_MODE_CONTINUOUS_PICTURE
                    )
                afModes.contains(CameraMetadata.CONTROL_AF_MODE_AUTO) ->
                    builder.set(
                        CaptureRequest.CONTROL_AF_MODE,
                        CameraMetadata.CONTROL_AF_MODE_AUTO
                    )
            }

            configureRequest?.invoke(builder)

            session.setRepeatingRequest(builder.build(), object :
                CameraCaptureSession.CaptureCallback() {
                override fun onCaptureCompleted(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    result: TotalCaptureResult
                ) {
                    fpsMonitor.onCaptureResult(result)?.let { stats ->
                        callbackExecutor.execute { target.onStats(stats) }
                    }
                }

                override fun onCaptureFailed(
                    session: CameraCaptureSession,
                    request: CaptureRequest,
                    failure: android.hardware.camera2.CaptureFailure
                ) {
                    callbackExecutor.execute { target.onFrameFailure(failure.reason) }
                }
            }, cameraHandler)

            callbackExecutor.execute { target.onConfigured(session) }
        } catch (t: Throwable) {
            dispatchError(target, "Unable to start the photo preview repeating request.", t)
            try { session.close() } catch (_: Exception) {}
        }
    }

    fun currentSession(): CameraCaptureSession? = currentSession

    fun close(onClosed: () -> Unit = {}) {
        cameraHandler.post {
            if (closeRequested) {
                if (closeCompletion == null) closeCompletion = onClosed
                return@post
            }
            closeRequested = true
            closeCompletion = onClosed
            if (configurationPending) return@post

            val session = currentSession
            if (session == null) {
                finishCloseCallback()
                return@post
            }
            try { session.stopRepeating() } catch (_: Exception) {}
            try {
                session.close()
            } catch (_: Exception) {
                currentSession = null
                finishCloseCallback()
            }
        }
    }

    private fun finishCloseCallback() {
        val callback = closeCompletion ?: return
        closeCompletion = null
        callbackExecutor.execute(callback)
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
