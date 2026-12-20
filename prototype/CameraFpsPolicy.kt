package com.xpanmode.app.prototype

import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.util.Range
import android.util.Size
import kotlin.math.abs
import kotlin.math.ceil

/**
 * Selects a preview stream using its minimum frame duration and the required
 * fixed AE FPS range. A request is not a guarantee: actual sensor timestamps
 * and final encoded MP4 sample PTS must also be measured.
 */
object CameraFpsPolicy {
    data class Selection(
        val size: Size?,
        val fpsRange: Range<Int>?,
        val exactTargetRangeAvailable: Boolean,
        val targetFps: Int,
        val estimatedMaxFps: Double?,
        val minimumFrameDurationNs: Long?,
        val reason: String
    )

    fun choose(
        characteristics: CameraCharacteristics,
        targetAspectRatio: Float,
        targetFps: Int = 60,
        maxWidth: Int = 1920,
        maxHeight: Int = 1440,
        requireExactRange: Boolean = true,
        requireKnownDuration: Boolean = true
    ): Selection {
        require(targetAspectRatio > 0f && targetAspectRatio.isFinite())
        require(targetFps > 0)
        require(maxWidth > 0 && maxHeight > 0)

        val map = characteristics.get(
            CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP
        ) ?: return fallback(targetFps, "Camera2 did not expose a stream configuration map.")

        val ranges = characteristics.get(
            CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
        )?.toList().orEmpty()
        val exact = ranges.firstOrNull { it.lower == targetFps && it.upper == targetFps }
        val selectedRange = when {
            exact != null -> exact
            requireExactRange -> null
            else -> ranges.filter { it.lower <= targetFps && it.upper == targetFps }
                .maxByOrNull { it.lower }
        } ?: return fallback(
            targetFps,
            "The camera does not advertise the exact fixed " + targetFps + "-" + targetFps + " AE range.",
            exact != null
        )

        val sizes = map.getOutputSizes(SurfaceTexture::class.java)
            ?.filter { it.width <= maxWidth && it.height <= maxHeight }
            .orEmpty()
        if (sizes.isEmpty()) {
            return fallback(targetFps, "No SurfaceTexture preview size matched the configured limits.", exact != null)
        }

        val frameBudgetNs = ceil(1_000_000_000.0 / targetFps).toLong()
        data class Candidate(val size: Size, val durationNs: Long, val aspectError: Float)

        val candidates = sizes.mapNotNull { size ->
            val duration = try {
                map.getOutputMinFrameDuration(SurfaceTexture::class.java, size)
            } catch (_: Throwable) {
                0L
            }
            if (requireKnownDuration && duration <= 0L) return@mapNotNull null
            if (duration > 0L && duration > frameBudgetNs) return@mapNotNull null
            Candidate(
                size,
                duration,
                abs(size.width.toFloat() / size.height - targetAspectRatio)
            )
        }

        val aspectCandidates = candidates.filter { it.aspectError <= MAX_ASPECT_ERROR }
        val pool = if (aspectCandidates.isNotEmpty()) aspectCandidates else candidates
        val chosen = pool.maxWithOrNull(
            compareBy<Candidate> { it.size.width.toLong() * it.size.height }
                .thenBy { -it.aspectError }
        ) ?: return fallback(
            targetFps,
            "No preview size has a known minimum frame duration compatible with " + targetFps + " FPS.",
            exact != null
        )

        val maxFps = chosen.durationNs.takeIf { it > 0L }?.let {
            1_000_000_000.0 / it.toDouble()
        }
        val reason = if (chosen.durationNs > 0L) {
            if (exact != null) {
                "Exact fixed AE range and preview output duration are compatible with " + targetFps + " FPS."
            } else {
                "An AE range capped at " + targetFps + " FPS and the preview output duration are compatible with the target."
            }
        } else {
            "Preview duration is unknown; actual frame rate requires device measurement."
        }

        return Selection(
            size = chosen.size,
            fpsRange = selectedRange,
            exactTargetRangeAvailable = exact != null,
            targetFps = targetFps,
            estimatedMaxFps = maxFps,
            minimumFrameDurationNs = chosen.durationNs.takeIf { it > 0L },
            reason = reason
        )
    }

    /** Session parameters are optional; repeat the same FPS range on the request. */
    fun applySessionFpsIfSupported(
        characteristics: CameraCharacteristics,
        builder: CaptureRequest.Builder,
        fpsRange: Range<Int>?
    ): Boolean {
        if (fpsRange == null) return false
        val supported = try {
            characteristics.getAvailableSessionKeys()
        } catch (_: Exception) {
            null
        } ?: return false
        if (!supported.contains(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE)) return false
        builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
        return true
    }

    private fun fallback(
        targetFps: Int,
        reason: String,
        exactAvailable: Boolean = false
    ) = Selection(
        size = null,
        fpsRange = null,
        exactTargetRangeAvailable = exactAvailable,
        targetFps = targetFps,
        estimatedMaxFps = null,
        minimumFrameDurationNs = null,
        reason = reason
    )

    private const val MAX_ASPECT_ERROR = 0.035f
}
