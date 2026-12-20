package com.xpanmode.app.prototype

import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.params.StreamConfigurationMap
import android.util.Range
import android.util.Size
import kotlin.math.abs

/**
 * Camera2 preview policy prototype.
 *
 * It chooses a preview size only after checking both the device's advertised
 * AE target-FPS ranges and the minimum frame duration for that output size.
 * This is a policy helper, not a guarantee that the HAL will deliver 60 new
 * frames every second. Runtime CaptureResult timestamps must still be measured.
 */
object CameraFpsPolicy {
    data class Selection(
        val size: Size,
        val fpsRange: Range<Int>?,
        val estimatedMaxFps: Double?,
        val exact60Requested: Boolean,
        val reason: String
    )

    fun choose(
        characteristics: CameraCharacteristics,
        targetAspectRatio: Float,
        maxWidth: Int = 1920,
        maxHeight: Int = 1440
    ): Selection {
        val map = characteristics.get(
            CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP
        ) ?: return Selection(
            Size(1280, 720), null, null, false,
            "No stream configuration map; using conservative fallback size."
        )

        val sizes = map.getOutputSizes(SurfaceTexture::class.java)
            ?.filter { it.width <= maxWidth && it.height <= maxHeight }
            .orEmpty()

        if (sizes.isEmpty()) {
            return Selection(
                Size(1280, 720), null, null, false,
                "No bounded SurfaceTexture sizes; fallback requires device validation."
            )
        }

        val ranges = characteristics.get(
            CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
        )?.toList().orEmpty()

        // A fixed [60,60] range is the strongest request. A [30,60] range
        // merely permits values in that interval; it does not promise 60 FPS.
        val exact60 = ranges.firstOrNull { it.lower == 60 && it.upper == 60 }
        val fpsRange = exact60 ?: ranges
            .filter { it.upper >= 60 }
            .maxWithOrNull(compareBy<Range<Int>> { it.lower }.thenBy { it.upper })

        val candidates = sizes.map { size ->
            val minDurationNs = try {
                map.getOutputMinFrameDuration(SurfaceTexture::class.java, size)
            } catch (_: Exception) {
                0L
            }
            val maxByDuration = if (minDurationNs > 0L) {
                1_000_000_000.0 / minDurationNs.toDouble()
            } else {
                null
            }
            val aspectError = abs(size.width.toFloat() / size.height - targetAspectRatio)
            Triple(size, maxByDuration, aspectError)
        }

        val capable = candidates.filter { (_, maxFps, aspectError) ->
            aspectError < 0.035f && (maxFps == null || maxFps >= 59.0)
        }

        val selected = (if (capable.isNotEmpty()) capable else candidates)
            .maxWithOrNull(
                compareBy<Triple<Size, Double?, Float>> { it.first.width.toLong() * it.first.height }
                    .thenBy { -it.third }
            )!!

        val durationFps = selected.second
        val exact = exact60 != null && (durationFps == null || durationFps >= 59.0)
        val reason = when {
            fpsRange == null -> "The camera does not advertise an AE range reaching 60 FPS."
            durationFps != null && durationFps < 59.0 ->
                "Selected output size has a reported minimum frame duration below 60 FPS capability."
            exact && durationFps == null ->
                "Exact 60-60 AE range exists, but minimum frame duration is unknown; runtime measurement is required."
            exact -> "Exact 60-60 AE range and reported output-size frame duration permit a 60 FPS request."
            else -> "A range reaching 60 exists, but it is not a fixed 60-60 guarantee."
        }

        return Selection(
            selected.first,
            fpsRange,
            durationFps,
            exact,
            reason
        )
    }
}
