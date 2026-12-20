package com.xpanmode.app.prototype

import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.util.Range
import android.view.Surface
import java.util.concurrent.Executor

/**
 * Probes whether a requested Camera2 output-surface combination is accepted.
 *
 * This checks stream-combination support only. It does not prove that the
 * session will deliver 60 FPS under real load, nor that a long recording will
 * remain stable after thermal throttling.
 */
object CameraSessionSupportProbe {
    data class Result(
        val supported: Boolean?,
        val sessionFpsParameterApplied: Boolean,
        val message: String
    )

    fun check(
        cameraDevice: CameraDevice,
        characteristics: CameraCharacteristics,
        surfaces: List<Surface>,
        fpsRange: Range<Int>? = null,
        physicalCameraId: String? = null,
        template: Int = CameraDevice.TEMPLATE_PREVIEW
    ): Result {
        if (surfaces.isEmpty()) {
            return Result(false, false, "At least one output Surface is required.")
        }
        if (surfaces.any { !it.isValid }) {
            return Result(false, false, "One or more output Surfaces are invalid.")
        }

        return try {
            val outputs = surfaces.map { surface ->
                OutputConfiguration(surface).also { output ->
                    physicalCameraId?.let { output.setPhysicalCameraId(it) }
                }
            }
            val config = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                outputs,
                Executor { command -> command.run() },
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(session: CameraCaptureSession) {
                        // The probe must not create or retain a live session.
                        session.close()
                    }

                    override fun onConfigureFailed(session: CameraCaptureSession) {
                        try { session.close() } catch (_: Exception) {}
                    }
                }
            )

            var applied = false
            if (fpsRange != null) {
                val builder = cameraDevice.createCaptureRequest(template)
                applied = CameraFpsPolicy.applySessionFpsIfSupported(
                    characteristics, builder, fpsRange
                )
                if (applied) config.setSessionParameters(builder.build())
            }

            val supported = cameraDevice.isSessionConfigurationSupported(config)
            Result(
                supported = supported,
                sessionFpsParameterApplied = applied,
                message = if (supported) {
                    "Camera2 advertises this output-surface combination as supported."
                } else {
                    "Camera2 does not advertise this output-surface combination as supported."
                }
            )
        } catch (t: UnsupportedOperationException) {
            Result(null, false, "This device does not support session-configuration probing.")
        } catch (t: Throwable) {
            Result(null, false, "Session probe failed: ${t.message}")
        }
    }
}
