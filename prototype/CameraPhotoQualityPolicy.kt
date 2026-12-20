package com.xpanmode.app.prototype

import android.graphics.ImageFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.CaptureRequest
import android.util.Size

/**
 * Selects a full-resolution photo output and applies the highest quality
 * processing modes advertised by the camera.
 *
 * JPEG is saved exactly as delivered by Camera2. RAW_SENSOR is saved as DNG
 * without JPEG conversion or pixel resampling.
 */
object CameraPhotoQualityPolicy {
    enum class Format(val imageFormat: Int, val extension: String, val label: String) {
        JPEG(ImageFormat.JPEG, "jpg", "JPEG"),
        RAW_DNG(ImageFormat.RAW_SENSOR, "dng", "RAW/DNG")
    }

    data class Profile(
        val format: Format,
        val size: Size,
        val jpegQuality: Int,
        val description: String
    )

    fun select(
        characteristics: CameraCharacteristics,
        format: Format = Format.JPEG
    ): Profile {
        val map = requireNotNull(
            characteristics.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        ) { "Camera2 did not expose a stream configuration map." }

        if (format == Format.RAW_DNG) {
            val supportsRaw = characteristics.get(
                CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES
            )?.contains(CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_RAW) == true
            require(supportsRaw) { "This camera does not advertise RAW_SENSOR capture." }
        }

        val sizes = map.getOutputSizes(format.imageFormat)
            ?.filter { it.width > 0 && it.height > 0 }
            .orEmpty()
        val largest = sizes.maxByOrNull { it.width.toLong() * it.height }
            ?: throw IllegalArgumentException("No ${format.label} output size is available.")

        return Profile(
            format = format,
            size = largest,
            jpegQuality = 100,
            description = "${format.label} ${largest.width}x${largest.height}" +
                if (format == Format.JPEG) " · JPEG quality 100" else " · sensor RAW in DNG"
        )
    }

    fun computeCaptureOrientation(
        sensorOrientationDegrees: Int,
        deviceOrientationDegrees: Int,
        frontFacing: Boolean
    ): Int {
        require(sensorOrientationDegrees in 0..359 && sensorOrientationDegrees % 90 == 0)
        require(deviceOrientationDegrees in 0..359 && deviceOrientationDegrees % 90 == 0)
        return if (frontFacing) {
            (sensorOrientationDegrees + deviceOrientationDegrees) % 360
        } else {
            (sensorOrientationDegrees - deviceOrientationDegrees + 360) % 360
        }
    }

    fun exifOrientationForDegrees(degrees: Int): Int {
        require(degrees in 0..359 && degrees % 90 == 0) {
            "Photo orientation must be 0, 90, 180, or 270 degrees."
        }
        return when (degrees) {
            90 -> android.media.ExifInterface.ORIENTATION_ROTATE_90
            180 -> android.media.ExifInterface.ORIENTATION_ROTATE_180
            270 -> android.media.ExifInterface.ORIENTATION_ROTATE_270
            else -> android.media.ExifInterface.ORIENTATION_NORMAL
        }
    }

    fun apply(
        characteristics: CameraCharacteristics,
        builder: CaptureRequest.Builder,
        profile: Profile,
        photoOrientationDegrees: Int
    ) {
        require(photoOrientationDegrees in 0..359 && photoOrientationDegrees % 90 == 0) {
            "Photo orientation must be 0, 90, 180, or 270 degrees."
        }

        if (profile.format == Format.JPEG) {
            builder.set(CaptureRequest.JPEG_QUALITY, profile.jpegQuality.toByte())
            builder.set(CaptureRequest.JPEG_ORIENTATION, photoOrientationDegrees)
        }

        val noiseModes = characteristics.get(
            CameraCharacteristics.NOISE_REDUCTION_AVAILABLE_NOISE_REDUCTION_MODES
        )
        if (noiseModes?.contains(CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY) == true) {
            builder.set(
                CaptureRequest.NOISE_REDUCTION_MODE,
                CameraMetadata.NOISE_REDUCTION_MODE_HIGH_QUALITY
            )
        }

        val edgeModes = characteristics.get(CameraCharacteristics.EDGE_AVAILABLE_EDGE_MODES)
        if (edgeModes?.contains(CameraMetadata.EDGE_MODE_HIGH_QUALITY) == true) {
            builder.set(CaptureRequest.EDGE_MODE, CameraMetadata.EDGE_MODE_HIGH_QUALITY)
        }

        val hotPixelModes = characteristics.get(
            CameraCharacteristics.HOT_PIXEL_AVAILABLE_HOT_PIXEL_MODES
        )
        if (hotPixelModes?.contains(CameraMetadata.HOT_PIXEL_MODE_HIGH_QUALITY) == true) {
            builder.set(
                CaptureRequest.HOT_PIXEL_MODE,
                CameraMetadata.HOT_PIXEL_MODE_HIGH_QUALITY
            )
        }

        val shadingModes = characteristics.get(CameraCharacteristics.SHADING_AVAILABLE_MODES)
        if (shadingModes?.contains(CameraMetadata.SHADING_MODE_HIGH_QUALITY) == true) {
            builder.set(CaptureRequest.SHADING_MODE, CameraMetadata.SHADING_MODE_HIGH_QUALITY)
        }
    }
}
