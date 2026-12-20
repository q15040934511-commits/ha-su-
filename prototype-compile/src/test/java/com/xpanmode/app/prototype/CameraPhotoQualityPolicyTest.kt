package com.xpanmode.app.prototype

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class CameraPhotoQualityPolicyTest {
    @Test
    fun mapsQuarterTurnsToExifOrientation() {
        assertEquals(
            android.media.ExifInterface.ORIENTATION_NORMAL,
            CameraPhotoQualityPolicy.exifOrientationForDegrees(0)
        )
        assertEquals(
            android.media.ExifInterface.ORIENTATION_ROTATE_90,
            CameraPhotoQualityPolicy.exifOrientationForDegrees(90)
        )
        assertEquals(
            android.media.ExifInterface.ORIENTATION_ROTATE_180,
            CameraPhotoQualityPolicy.exifOrientationForDegrees(180)
        )
        assertEquals(
            android.media.ExifInterface.ORIENTATION_ROTATE_270,
            CameraPhotoQualityPolicy.exifOrientationForDegrees(270)
        )
    }

    @Test
    fun computesBackCameraOrientation() {
        assertEquals(
            0,
            CameraPhotoQualityPolicy.computeCaptureOrientation(
                sensorOrientationDegrees = 90,
                deviceOrientationDegrees = 90,
                frontFacing = false
            )
        )
        assertEquals(
            270,
            CameraPhotoQualityPolicy.computeCaptureOrientation(
                sensorOrientationDegrees = 90,
                deviceOrientationDegrees = 180,
                frontFacing = false
            )
        )
    }

    @Test
    fun computesFrontCameraOrientation() {
        assertEquals(
            0,
            CameraPhotoQualityPolicy.computeCaptureOrientation(
                sensorOrientationDegrees = 270,
                deviceOrientationDegrees = 90,
                frontFacing = true
            )
        )
    }

    @Test
    fun rejectsUnsupportedOrientation() {
        try {
            CameraPhotoQualityPolicy.exifOrientationForDegrees(45)
            fail("A non-right-angle orientation must be rejected.")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }
}
