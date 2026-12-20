package com.xpanmode.app.prototype

import android.annotation.SuppressLint
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.os.Handler
import android.util.Range
import android.view.Surface
import java.io.File
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Owns the CameraDevice lifecycle and serializes photo/recording mode changes.
 *
 * The preview Surface belongs to the host UI and is never released here.
 * ImageReader, CameraCaptureSession and VideoRecordingController resources
 * are owned and closed in dependency order by this coordinator.
 */
class CameraLifecycleCoordinator(
    context: Context,
    private val cameraHandler: Handler,
    private val callbackExecutor: Executor,
    private val previewSurface: Surface,
    private val targetFps: Int = 60
) {
    enum class State {
        CLOSED,
        OPENING,
        CONFIGURING_PHOTO,
        PHOTO_READY,
        SWITCHING_TO_VIDEO,
        PREPARING_RECORDING,
        RECORDING,
        STOPPING_RECORDING,
        CLOSING,
        ERROR
    }

    interface Listener {
        fun onStateChanged(state: State) {}
        fun onCameraOpened(cameraId: String) {}
        fun onPhotoProfileReady(profile: CameraPhotoQualityPolicy.Profile) {}
        fun onPreviewStats(stats: CameraPreviewFpsMonitor.Stats) {}
        fun onPhotoSaved(file: File, profile: CameraPhotoQualityPolicy.Profile) {}
        fun onRecordingStateChanged(state: VideoRecordingController.State) {}
        fun onRecordingStats(stats: CameraPreviewFpsMonitor.Stats) {}
        fun onRecordingFrameFailure(reason: Int) {}
        fun onRecordingSaved(file: File) {}
        fun onError(message: String, cause: Throwable? = null) {}
        fun onClosed() {}
    }

    @Volatile
    var state: State = State.CLOSED
        private set

    private val contextOrApp = context.applicationContext
    private val manager = contextOrApp.getSystemService(Context.CAMERA_SERVICE) as CameraManager
    private val photoIoExecutor: ExecutorService = Executors.newSingleThreadExecutor { task ->
        Thread(task, "camera-photo-writer").apply { isDaemon = true }
    }

    private var listener: Listener? = null
    private var cameraId: String? = null
    private var lastCameraId: String? = null
    private var characteristics: CameraCharacteristics? = null
    private var cameraDevice: CameraDevice? = null
    private var photoFormat = CameraPhotoQualityPolicy.Format.JPEG
    private var photoSession: CameraPhotoPreviewSession? = null
    private var photoPipeline: CameraPhotoCapturePipeline? = null
    private var recordingController: VideoRecordingController? = null
    private var closeRequested = false
    private var closeCallbackSent = false
    private var cameraCloseStarted = false
    private var photoTransitionPending = false
    private var hostResumePending = false
    private var hostResumeOpenQueued = false
    private var disposed = false
    private var cleanupRetryIssued = false
    private var generation = 0

    /**
     * Opens a Camera2 device and automatically creates the initial photo
     * session. Camera permission must already have been granted by the host.
     */
    @SuppressLint("MissingPermission")
    fun open(
        id: String,
        format: CameraPhotoQualityPolicy.Format = CameraPhotoQualityPolicy.Format.JPEG,
        listener: Listener
    ) {
        cameraHandler.post {
            if (hostResumeOpenQueued) {
                hostResumeOpenQueued = false
                if (!hostResumePending) return@post
            }
            if (disposed) {
                dispatchError(listener, "CameraLifecycleCoordinator has already been disposed.")
                return@post
            }
            if (state != State.CLOSED || cameraDevice != null) {
                dispatchError(listener, "The camera coordinator is already active.")
                return@post
            }
            this.listener = listener
            cameraId = id
            lastCameraId = id
            photoFormat = format
            closeRequested = false
            closeCallbackSent = false
            cameraCloseStarted = false
            photoTransitionPending = false
            hostResumePending = false
            hostResumeOpenQueued = false
            val openGeneration = ++generation
            setState(State.OPENING)

            if (contextOrApp.checkSelfPermission(Manifest.permission.CAMERA) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                cameraId = null
                setState(State.CLOSED)
                dispatchError(
                    listener,
                    "Camera permission has not been granted.",
                    SecurityException("CAMERA permission is required.")
                )
                finishClosedState()
                return@post
            }

            try {
                manager.openCamera(id, object : CameraDevice.StateCallback() {
                    override fun onOpened(device: CameraDevice) {
                        if (openGeneration != generation) {
                            device.close()
                            return
                        }
                        cameraDevice = device
                        if (closeRequested) {
                            finishCloseCamera()
                            return
                        }
                        try {
                            if (contextOrApp.checkSelfPermission(Manifest.permission.CAMERA) !=
                                PackageManager.PERMISSION_GRANTED
                            ) {
                                throw SecurityException("CAMERA permission was revoked while opening the device.")
                            }
                            characteristics = manager.getCameraCharacteristics(id)
                            callbackExecutor.execute {
                                this@CameraLifecycleCoordinator.listener?.onCameraOpened(id)
                            }
                            configurePhotoMode()
                        } catch (t: Throwable) {
                            handleCameraFailure("Unable to read camera characteristics.", t, device)
                        }
                    }

                    override fun onDisconnected(device: CameraDevice) {
                        if (openGeneration != generation) {
                            device.close()
                            return
                        }
                        handleCameraFailure(
                            "Camera2 disconnected the camera device.",
                            null,
                            device
                        )
                    }

                    override fun onError(device: CameraDevice, error: Int) {
                        if (openGeneration != generation) {
                            device.close()
                            return
                        }
                        handleCameraFailure(
                            "Camera2 reported a device error (code=$error).",
                            null,
                            device
                        )
                    }

                    override fun onClosed(device: CameraDevice) {
                        if (openGeneration != generation) return
                        if (cameraDevice === device) cameraDevice = null
                        if (closeRequested) {
                            if (cameraCloseStarted && recordingController == null) {
                                finishClosedState()
                            } else if (recordingController == null) {
                                finishCloseCamera()
                            }
                        } else {
                            dispatchError(
                                this@CameraLifecycleCoordinator.listener,
                                "CameraDevice closed unexpectedly."
                            )
                            closeRequested = true
                            setState(State.CLOSING)
                            val controller = recordingController
                            if (controller != null) {
                                when (controller.state) {
                                    VideoRecordingController.State.PREPARING,
                                    VideoRecordingController.State.RECORDING,
                                    VideoRecordingController.State.ERROR -> controller.cancel()
                                    VideoRecordingController.State.STOPPING -> Unit
                                    VideoRecordingController.State.IDLE -> {
                                        try { controller.dispose() } catch (_: Exception) {}
                                        recordingController = null
                                        finishCloseCamera()
                                    }
                                }
                            } else {
                                finishCloseCamera()
                            }
                        }
                    }
                }, cameraHandler)
            } catch (t: Throwable) {
                cameraId = null
                characteristics = null
                setState(State.CLOSED)
                dispatchError(listener, "Unable to open camera $id.", t)
                finishClosedState()
            }
        }
    }

    /** Call from the host Activity/Fragment when its camera UI stops. */
    fun onHostStopped() {
        cameraHandler.post {
            hostResumePending = false
            closeOnCameraThread()
        }
    }

    /**
     * Call when the host camera UI becomes active again. Reopens the last
     * selected camera and photo format after the previous close has completed.
     */
    fun onHostResumed() {
        cameraHandler.post {
            if (disposed) return@post
            hostResumePending = true
            reopenAfterHostResumeIfReady()
        }
    }

    private fun reopenAfterHostResumeIfReady() {
        if (!hostResumePending || hostResumeOpenQueued || disposed || state != State.CLOSED) return
        val id = lastCameraId ?: return
        val target = listener ?: return
        hostResumeOpenQueued = true
        open(id, photoFormat, target)
    }

    /** Switches between JPEG and RAW/DNG while preserving the open device. */
    fun setPhotoFormat(format: CameraPhotoQualityPolicy.Format) {
        cameraHandler.post {
            if (state != State.PHOTO_READY) {
                dispatchError(listener, "Photo format can only be changed while photo preview is ready.")
                return@post
            }
            if (photoFormat == format) return@post
            val cameraInfo = characteristics ?: run {
                dispatchError(listener, "Camera characteristics are unavailable.")
                return@post
            }
            try {
                CameraPhotoQualityPolicy.select(cameraInfo, format)
            } catch (t: Throwable) {
                dispatchError(listener, "The selected photo format is not supported by this camera.", t)
                return@post
            }
            setState(State.CONFIGURING_PHOTO)
            photoTransitionPending = true
            closePhotoResources {
                photoTransitionPending = false
                if (closeRequested) {
                    finishCloseCamera()
                } else {
                    photoFormat = format
                    configurePhotoMode()
                }
            }
        }
    }

    /** Captures the selected full-resolution JPEG or RAW/DNG profile. */
    fun capturePhoto(file: File, deviceOrientationDegrees: Int = 0) {
        cameraHandler.post {
            if (state != State.PHOTO_READY) {
                dispatchError(listener, "The camera is not ready for photo capture.")
                return@post
            }
            val session = photoSession?.currentSession()
            val pipeline = photoPipeline
            if (session == null || pipeline == null) {
                dispatchError(listener, "The photo capture session is not available.")
                return@post
            }
            val cameraInfo = characteristics ?: run {
                dispatchError(listener, "Camera characteristics are unavailable.")
                return@post
            }
            val sensorOrientation = cameraInfo.get(CameraCharacteristics.SENSOR_ORIENTATION) ?: 0
            val frontFacing = cameraInfo.get(CameraCharacteristics.LENS_FACING) ==
                CameraCharacteristics.LENS_FACING_FRONT
            val captureOrientation = try {
                CameraPhotoQualityPolicy.computeCaptureOrientation(
                    sensorOrientation,
                    deviceOrientationDegrees,
                    frontFacing
                )
            } catch (t: IllegalArgumentException) {
                dispatchError(listener, "Invalid device orientation.", t)
                return@post
            }

            pipeline.capture(
                session = session,
                file = file,
                photoOrientationDegrees = captureOrientation,
                listener = object : CameraPhotoCapturePipeline.Listener {
                    override fun onSaved(
                        file: File,
                        profile: CameraPhotoQualityPolicy.Profile
                    ) {
                        val target = listener ?: return
                        callbackExecutor.execute { target.onPhotoSaved(file, profile) }
                    }

                    override fun onError(message: String, cause: Throwable?) {
                        dispatchError(listener, message, cause)
                    }
                }
            )
        }
    }

    /**
     * Replaces the photo session with a video session. The caller chooses
     * resolution and bitrate; 60 FPS is the default recording target.
     */
    fun startRecording(
        file: File,
        width: Int = 1920,
        height: Int = 1080,
        fps: Int = 60,
        bitRate: Int = 20_000_000,
        orientationHint: Int = 0,
        physicalCameraId: String? = null
    ) {
        cameraHandler.post {
            if (state != State.PHOTO_READY) {
                dispatchError(listener, "Video recording can only start from photo-ready state.")
                return@post
            }
            if (contextOrApp.checkSelfPermission(Manifest.permission.RECORD_AUDIO) !=
                PackageManager.PERMISSION_GRANTED
            ) {
                dispatchError(
                    listener,
                    "Microphone permission is required for AAC audio recording.",
                    SecurityException("RECORD_AUDIO permission has not been granted.")
                )
                return@post
            }
            val device = cameraDevice
            val cameraInfo = characteristics
            if (device == null || cameraInfo == null) {
                dispatchError(listener, "CameraDevice is not available.")
                return@post
            }
            setState(State.SWITCHING_TO_VIDEO)
            photoTransitionPending = true
            closePhotoResources {
                photoTransitionPending = false
                if (closeRequested) {
                    finishCloseCamera()
                    return@closePhotoResources
                }
                val controller = VideoRecordingController(
                    context = contextOrApp,
                    cameraDevice = device,
                    characteristics = cameraInfo,
                    previewSurface = previewSurface,
                    cameraHandler = cameraHandler,
                    callbackExecutor = callbackExecutor,
                    fpsRange = chooseFpsRange(cameraInfo, fps),
                    width = width,
                    height = height,
                    fps = fps,
                    bitRate = bitRate,
                    orientationHint = orientationHint,
                    physicalCameraId = physicalCameraId
                )
                recordingController = controller
                cleanupRetryIssued = false
                val accepted = controller.start(file, object : VideoRecordingController.Listener {
                    override fun onStateChanged(state: VideoRecordingController.State) {
                        when (state) {
                            VideoRecordingController.State.PREPARING ->
                                setState(State.PREPARING_RECORDING)
                            VideoRecordingController.State.RECORDING ->
                                setState(State.RECORDING)
                            VideoRecordingController.State.STOPPING ->
                                setState(State.STOPPING_RECORDING)
                            VideoRecordingController.State.ERROR ->
                                setState(State.ERROR)
                            VideoRecordingController.State.IDLE -> Unit
                        }
                        val target = listener ?: return
                        callbackExecutor.execute { target.onRecordingStateChanged(state) }
                    }

                    override fun onStats(stats: CameraPreviewFpsMonitor.Stats) {
                        val target = listener ?: return
                        callbackExecutor.execute { target.onRecordingStats(stats) }
                    }

                    override fun onFrameFailure(reason: Int) {
                        val target = listener ?: return
                        callbackExecutor.execute { target.onRecordingFrameFailure(reason) }
                    }

                    override fun onSaved(file: File) {
                        finishRecording(file, null)
                    }

                    override fun onError(message: String, cause: Throwable?) {
                        finishRecording(null, message to cause)
                    }
                })
                if (!accepted) {
                    recordingController = null
                    try { controller.dispose() } catch (_: Exception) {}
                    dispatchError(listener, "The video recorder rejected the start request.")
                    if (closeRequested) finishCloseCamera() else configurePhotoMode()
                }
            }
        }
    }

    fun stopRecording(): Boolean {
        val controller = recordingController ?: return false
        return controller.stop()
    }

    /**
     * Closes active resources. A recording already in progress is finalized;
     * a recording still preparing is cancelled and its temporary file removed.
     */
    fun close() {
        cameraHandler.post { closeOnCameraThread() }
    }

    private fun closeOnCameraThread() {
        if (state == State.CLOSED && cameraDevice == null) {
            finishClosedState()
            return
        }
        val openingWithoutDevice = state == State.OPENING && cameraDevice == null
        closeRequested = true
        setState(State.CLOSING)

        val controller = recordingController
        if (controller != null) {
            when (controller.state) {
                VideoRecordingController.State.PREPARING,
                VideoRecordingController.State.ERROR -> controller.cancel()
                VideoRecordingController.State.RECORDING -> controller.stop()
                VideoRecordingController.State.STOPPING -> Unit
                VideoRecordingController.State.IDLE -> {
                    try { controller.dispose() } catch (_: Exception) {}
                    recordingController = null
                    finishCloseCamera()
                }
            }
            return
        }
        if (openingWithoutDevice) return
        finishCloseCamera()
    }

    /** Call after close() has completed and the coordinator will never reopen. */
    fun dispose() {
        cameraHandler.post {
            check(state == State.CLOSED && cameraDevice == null) {
                "Close the camera before disposing the lifecycle coordinator."
            }
            if (disposed) return@post
            disposed = true
            photoIoExecutor.shutdown()
        }
    }

    private fun configurePhotoMode() {
        if (closeRequested) {
            finishCloseCamera()
            return
        }
        val device = cameraDevice
        val cameraInfo = characteristics
        if (device == null || cameraInfo == null) {
            handleCameraFailure("Cannot configure photo mode without an open camera.", null, device)
            return
        }

        try {
            setState(State.CONFIGURING_PHOTO)
            val pipeline = CameraPhotoCapturePipeline.create(
                cameraDevice = device,
                characteristics = cameraInfo,
                format = photoFormat,
                cameraHandler = cameraHandler,
                ioExecutor = photoIoExecutor,
                callbackExecutor = callbackExecutor
            )
            photoPipeline = pipeline

            val session = CameraPhotoPreviewSession(
                cameraDevice = device,
                characteristics = cameraInfo,
                previewSurface = previewSurface,
                stillOutputSurfaces = listOf(pipeline.outputSurface),
                fpsRange = chooseFpsRange(cameraInfo, targetFps),
                cameraHandler = cameraHandler,
                callbackExecutor = callbackExecutor,
                targetFps = targetFps
            )
            photoSession = session
            session.start(object : CameraPhotoPreviewSession.Listener {
                override fun onConfigured(session: android.hardware.camera2.CameraCaptureSession) {
                    if (closeRequested) {
                        finishCloseCamera()
                        return
                    }
                    val target = listener
                    if (target != null) {
                        callbackExecutor.execute {
                            target.onPhotoProfileReady(pipeline.profile)
                        }
                    }
                    setState(State.PHOTO_READY)
                }

                override fun onStats(stats: CameraPreviewFpsMonitor.Stats) {
                    val target = listener ?: return
                    callbackExecutor.execute { target.onPreviewStats(stats) }
                }

                override fun onFrameFailure(reason: Int) {
                    dispatchError(listener, "Photo preview frame failed (reason=$reason).")
                }

                override fun onError(message: String, cause: Throwable?) {
                    handleCameraFailure(message, cause, cameraDevice)
                }
            })
        } catch (t: Throwable) {
            handleCameraFailure("Unable to configure the photo capture pipeline.", t, device)
        }
    }

    private fun closePhotoResources(afterClosed: () -> Unit) {
        val session = photoSession
        val pipeline = photoPipeline
        photoSession = null
        photoPipeline = null

        val closePipeline = {
            if (pipeline == null) {
                cameraHandler.post(afterClosed)
            } else {
                pipeline.close {
                    cameraHandler.post(afterClosed)
                }
            }
        }

        if (session == null) {
            closePipeline()
        } else {
            session.close {
                cameraHandler.post { closePipeline() }
            }
        }
    }

    private fun finishRecording(
        savedFile: File?,
        error: Pair<String, Throwable?>?
    ) {
        cameraHandler.post {
            val controller = recordingController
            if (controller?.state == VideoRecordingController.State.ERROR) {
                // Retry once automatically. If the platform encoder is still
                // stuck, keep the controller and its resource references alive
                // instead of silently dropping them or claiming IDLE.
                if (!cleanupRetryIssued) {
                    cleanupRetryIssued = true
                    if (controller.retryCleanup()) return@post
                }
                setState(State.ERROR)
                if (error != null) dispatchError(listener, error.first, error.second)
                else dispatchError(
                    listener,
                    "Video encoder cleanup is incomplete; resources are still retained."
                )
                return@post
            }

            recordingController = null
            try {
                controller?.dispose()
            } catch (t: Throwable) {
                dispatchError(listener, "Unable to dispose the completed video recorder.", t)
            }

            if (savedFile != null) {
                val target = listener
                if (target != null) callbackExecutor.execute { target.onRecordingSaved(savedFile) }
            }
            if (error != null) dispatchError(listener, error.first, error.second)

            if (closeRequested) {
                finishCloseCamera()
            } else {
                configurePhotoMode()
            }
        }
    }

    private fun handleCameraFailure(
        message: String,
        cause: Throwable?,
        device: CameraDevice?
    ) {
        cameraHandler.post {
            if (device != null && cameraDevice == null) cameraDevice = device
            dispatchError(listener, message, cause)
            closeRequested = true
            setState(State.CLOSING)

            val controller = recordingController
            if (controller != null) {
                when (controller.state) {
                    VideoRecordingController.State.PREPARING,
                    VideoRecordingController.State.RECORDING,
                    VideoRecordingController.State.ERROR -> controller.cancel()
                    VideoRecordingController.State.STOPPING -> Unit
                    VideoRecordingController.State.IDLE -> {
                        try { controller.dispose() } catch (_: Exception) {}
                        recordingController = null
                        finishCloseCamera()
                    }
                }
            } else {
                finishCloseCamera()
            }
        }
    }

    private fun finishCloseCamera() {
        if (recordingController != null || photoTransitionPending || cameraCloseStarted) return
        val device = cameraDevice
        if (device == null && state == State.OPENING) return
        cameraCloseStarted = true

        closePhotoResources {
            if (device == null) {
                finishClosedState()
            } else {
                try {
                    device.close()
                } catch (t: Throwable) {
                    dispatchError(listener, "Unable to close CameraDevice.", t)
                    if (cameraDevice === device) cameraDevice = null
                    finishClosedState()
                }
            }
        }
    }

    private fun finishClosedState() {
        characteristics = null
        cameraId = null
        photoSession = null
        photoPipeline = null
        recordingController = null
        cameraCloseStarted = false
        photoTransitionPending = false
        setState(State.CLOSED)
        if (!closeCallbackSent) {
            closeCallbackSent = true
            val target = listener
            if (target != null) callbackExecutor.execute { target.onClosed() }
        }
        cameraHandler.post { reopenAfterHostResumeIfReady() }
    }

    private fun chooseFpsRange(
        characteristics: CameraCharacteristics,
        requestedFps: Int
    ): Range<Int>? {
        val ranges = characteristics.get(
            CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
        )?.toList().orEmpty()
        return ranges.firstOrNull { it.lower == requestedFps && it.upper == requestedFps }
            ?: ranges.filter { it.lower <= requestedFps && it.upper >= requestedFps }
                .maxWithOrNull(
                    compareBy<Range<Int>> { it.lower }.thenBy { -it.upper }
                )
    }

    private fun setState(next: State) {
        state = next
        val target = listener ?: return
        callbackExecutor.execute { target.onStateChanged(next) }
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
