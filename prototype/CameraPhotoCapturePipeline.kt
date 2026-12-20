package com.xpanmode.app.prototype

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureFailure
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.DngCreator
import android.hardware.camera2.TotalCaptureResult
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.view.Surface
import java.io.File
import java.io.IOException
import java.util.concurrent.Executor

/**
 * Captures one full-resolution JPEG or RAW/DNG photo at a time.
 *
 * The ImageReader is an output of the photo CameraCaptureSession. Close this
 * pipeline only after that session has reported onClosed(), so Camera2 no
 * longer references its reader Surface.
 */
class CameraPhotoCapturePipeline private constructor(
    private val cameraDevice: CameraDevice,
    private val characteristics: CameraCharacteristics,
    private val cameraHandler: Handler,
    private val ioExecutor: Executor,
    private val callbackExecutor: Executor,
    val profile: CameraPhotoQualityPolicy.Profile,
    private val imageReader: ImageReader
) {
    interface Listener {
        fun onSaved(file: File, profile: CameraPhotoQualityPolicy.Profile)
        fun onError(message: String, cause: Throwable? = null)
    }

    val outputSurface: Surface
        get() = imageReader.surface

    private var closed = false
    private var inFlight = false
    private var outputFile: File? = null
    private var activeListener: Listener? = null
    private var pendingRawResult: TotalCaptureResult? = null
    private var pendingRawImage: Image? = null
    private var pendingOrientationDegrees = 0
    private var outputFileReserved = false

    init {
        imageReader.setOnImageAvailableListener({ reader ->
            onImageAvailable(reader)
        }, cameraHandler)
    }

    fun capture(
        session: CameraCaptureSession,
        file: File,
        photoOrientationDegrees: Int = 0,
        listener: Listener
    ) {
        cameraHandler.post {
            if (closed) {
                dispatchError(listener, "Photo capture pipeline is already closed.")
                return@post
            }
            if (inFlight) {
                dispatchError(listener, "Another photo capture is still in progress.")
                return@post
            }
            if (file.exists()) {
                dispatchError(listener, "The destination file already exists.")
                return@post
            }
            if (photoOrientationDegrees !in 0..359 || photoOrientationDegrees % 90 != 0) {
                dispatchError(listener, "Photo orientation must be 0, 90, 180, or 270 degrees.")
                return@post
            }

            inFlight = true
            outputFile = file
            activeListener = listener
            pendingRawResult = null
            pendingRawImage = null
            pendingOrientationDegrees = photoOrientationDegrees
            outputFileReserved = false

            try {
                val parent = file.parentFile
                if (parent != null && !parent.exists() && !parent.mkdirs()) {
                    throw IOException("Unable to create photo directory: ${parent.absolutePath}")
                }
                if (!file.createNewFile()) {
                    throw IOException("The destination file already exists.")
                }
                outputFileReserved = true

                val builder = cameraDevice.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE)
                builder.addTarget(imageReader.surface)
                builder.set(CaptureRequest.CONTROL_MODE, CameraMetadata.CONTROL_MODE_AUTO)
                builder.set(CaptureRequest.CONTROL_AE_MODE, CameraMetadata.CONTROL_AE_MODE_ON)
                builder.set(CaptureRequest.CONTROL_AWB_MODE, CameraMetadata.CONTROL_AWB_MODE_AUTO)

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
                        builder.set(CaptureRequest.CONTROL_AF_MODE, CameraMetadata.CONTROL_AF_MODE_AUTO)
                }

                CameraPhotoQualityPolicy.apply(
                    characteristics, builder, profile, photoOrientationDegrees
                )

                session.capture(builder.build(), object : CameraCaptureSession.CaptureCallback() {
                    override fun onCaptureCompleted(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        result: TotalCaptureResult
                    ) {
                        if (profile.format == CameraPhotoQualityPolicy.Format.RAW_DNG) {
                            pendingRawResult = result
                            finishRawCaptureIfReady()
                        }
                    }

                    override fun onCaptureFailed(
                        session: CameraCaptureSession,
                        request: CaptureRequest,
                        failure: CaptureFailure
                    ) {
                        failCapture(
                            "Camera2 failed to capture the photo (reason=${failure.reason})."
                        )
                    }
                }, cameraHandler)
            } catch (t: Throwable) {
                failCapture("Unable to submit the photo capture request.", t)
            }
        }
    }

    private fun onImageAvailable(reader: ImageReader) {
        val image = try {
            reader.acquireNextImage()
        } catch (t: Throwable) {
            failCapture("Unable to acquire the captured image.", t)
            null
        } ?: return

        if (!inFlight || closed) {
            image.close()
            return
        }

        when (profile.format) {
            CameraPhotoQualityPolicy.Format.JPEG -> {
                val file = outputFile
                val target = activeListener
                clearPendingCapture()
                if (file == null || target == null) {
                    image.close()
                    return
                }
                ioExecutor.execute {
                    try {
                        val plane = image.planes.firstOrNull()
                            ?: throw IOException("JPEG image has no data plane.")
                        val buffer = plane.buffer
                        val bytes = ByteArray(buffer.remaining())
                        buffer.get(bytes)
                        if (bytes.isEmpty()) throw IOException("Camera2 returned an empty JPEG.")
                        file.outputStream().use { it.write(bytes) }
                        dispatchSaved(target, file)
                    } catch (t: Throwable) {
                        try { file.delete() } catch (_: Exception) {}
                        dispatchError(target, "Unable to save the JPEG photo.", t)
                    } finally {
                        image.close()
                    }
                }
            }
            CameraPhotoQualityPolicy.Format.RAW_DNG -> {
                pendingRawImage?.close()
                pendingRawImage = image
                finishRawCaptureIfReady()
            }
        }
    }

    private fun finishRawCaptureIfReady() {
        val image = pendingRawImage ?: return
        val result = pendingRawResult ?: return
        val file = outputFile ?: return
        val target = activeListener ?: return
        val orientationDegrees = pendingOrientationDegrees
        pendingRawImage = null
        pendingRawResult = null
        clearPendingCapture()

        ioExecutor.execute {
            var dng: DngCreator? = null
            try {
                dng = DngCreator(characteristics, result)
                dng.setOrientation(
                    CameraPhotoQualityPolicy.exifOrientationForDegrees(orientationDegrees)
                )
                file.outputStream().use { output ->
                    dng.writeImage(output, image)
                }
                dispatchSaved(target, file)
            } catch (t: Throwable) {
                try { file.delete() } catch (_: Exception) {}
                dispatchError(target, "Unable to save the RAW photo as DNG.", t)
            } finally {
                try { dng?.close() } catch (_: Exception) {}
                image.close()
            }
        }
    }

    private fun failCapture(message: String, cause: Throwable? = null) {
        val target = activeListener
        val file = outputFile
        val reserved = outputFileReserved
        pendingRawImage?.close()
        clearPendingCapture()
        if (file != null && reserved) {
            try { file.delete() } catch (_: Exception) {}
        }
        if (target != null) dispatchError(target, message, cause)
    }

    private fun clearPendingCapture() {
        inFlight = false
        outputFile = null
        activeListener = null
        pendingRawResult = null
        pendingRawImage = null
        pendingOrientationDegrees = 0
        outputFileReserved = false
    }

    fun close(onClosed: () -> Unit = {}) {
        cameraHandler.post {
            if (closed) {
                callbackExecutor.execute(onClosed)
                return@post
            }
            closed = true
            imageReader.setOnImageAvailableListener(null, null)
            pendingRawImage?.close()
            pendingRawImage = null
            if (inFlight) {
                val target = activeListener
                val file = outputFile
                val reserved = outputFileReserved
                if (target != null) {
                    dispatchError(target, "Photo capture was interrupted because the camera pipeline closed.")
                }
                clearPendingCapture()
                if (reserved && file != null) {
                    try { file.delete() } catch (_: Exception) {}
                }
            }
            try { imageReader.close() } catch (_: Exception) {}
            callbackExecutor.execute(onClosed)
        }
    }

    private fun dispatchSaved(target: Listener, file: File) {
        callbackExecutor.execute { target.onSaved(file, profile) }
    }

    private fun dispatchError(target: Listener, message: String, cause: Throwable? = null) {
        callbackExecutor.execute { target.onError(message, cause) }
    }

    companion object {
        fun create(
            cameraDevice: CameraDevice,
            characteristics: CameraCharacteristics,
            format: CameraPhotoQualityPolicy.Format,
            cameraHandler: Handler,
            ioExecutor: Executor,
            callbackExecutor: Executor
        ): CameraPhotoCapturePipeline {
            val profile = CameraPhotoQualityPolicy.select(characteristics, format)
            val reader = ImageReader.newInstance(
                profile.size.width,
                profile.size.height,
                profile.format.imageFormat,
                2
            )
            return CameraPhotoCapturePipeline(
                cameraDevice = cameraDevice,
                characteristics = characteristics,
                cameraHandler = cameraHandler,
                ioExecutor = ioExecutor,
                callbackExecutor = callbackExecutor,
                profile = profile,
                imageReader = reader
            )
        }
    }
}
