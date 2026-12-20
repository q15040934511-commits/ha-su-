package com.xpanmode.app.prototype

import android.graphics.SurfaceTexture
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.StreamConfigurationMap
import android.util.Range
import android.util.Size
import kotlin.math.abs
import kotlin.math.max

/**
 * Selects a preview stream using both AE FPS ranges and the minimum frame
 * durations of every output that will be configured in the same session.
 *
 * A chosen range is a request, not an FPS guarantee. The real camera cadence
 * must be measured from CaptureResult.SENSOR_TIMESTAMP.
 */
object CameraFpsPolicy {
    data class AdditionalOutput(
        val format: Int,
        val size: Size,
        val label: String
    )

    data class Selection(
        val size: Size,
        val fpsRange: Range<Int>?,
        val exact60RangeAvailable: Boolean,
        val estimatedMaxFps: Double?,
        val combinedMinFrameDurationNs: Long?,
        val allOutputDurationsKnown: Boolean,
        val reason: String
    )

    fun choose(
        characteristics: CameraCharacteristics,
        targetAspectRatio: Float,
        additionalOutputs: List<AdditionalOutput> = emptyList(),
        maxWidth: Int = 1920,
        maxHeight: Int = 1440
    ): Selection {
        require(targetAspectRatio > 0f && targetAspectRatio.isFinite())
        require(maxWidth > 0 && maxHeight > 0)

        val map = characteristics.get(
            CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP
        ) ?: return fallback("Camera2 did not expose a stream configuration map.")

        val sizes = map.getOutputSizes(SurfaceTexture::class.java)
            ?.filter { it.width <= maxWidth && it.height <= maxHeight }
            .orEmpty()

        if (sizes.isEmpty()) {
            return fallback("No SurfaceTexture preview size matched the configured limits.")
        }

        val ranges = characteristics.get(
            CameraCharacteristics.CONTROL_AE_AVAILABLE_TARGET_FPS_RANGES
        )?.toList().orEmpty()

        val exact60 = ranges.firstOrNull { it.lower == 60 && it.upper == 60 }
        val fpsRange = exact60 ?: ranges
            .filter { it.lower <= 60 && it.upper >= 60 }
            .maxWithOrNull(
                compareBy<Range<Int>> { it.lower }
                    .thenBy { -it.upper }
            )

        val candidates = sizes.map { size ->
            val durations = ArrayList<Long>()
            durations += safeMinDuration(map, SurfaceTexture::class.java, size)
            additionalOutputs.forEach { output ->
                durations += safeMinDuration(map, output.format, output.size)
            }

            val allKnown = durations.all { it > 0L }
            val knownMaximum = durations.filter { it > 0L }.maxOrNull()
            val estimated = knownMaximum?.let { 1_000_000_000.0 / it }
            val combined = if (allKnown) knownMaximum else null
            val aspectError = abs(size.width.toFloat() / size.height - targetAspectRatio)
            Candidate(size, combined, estimated, allKnown, aspectError)
        }

        // Conservative candidates: every configured output duration is known
        // and their slowest minimum frame duration can sustain 60 FPS.
        val capable = candidates.filter {
            it.allDurationsKnown &&
                it.combinedMinDurationNs != null &&
                it.combinedMinDurationNs <= FRAME_60_NS &&
                it.aspectError <= MAX_ASPECT_ERROR
        }

        val aspectMatched = candidates.filter { it.aspectError <= MAX_ASPECT_ERROR }
        val pool = when {
            capable.isNotEmpty() -> capable
            aspectMatched.isNotEmpty() -> aspectMatched
            else -> candidates
        }

        val chosen = pool.maxWithOrNull(
            compareBy<Candidate> { it.size.width.toLong() * it.size.height }
                .thenBy { -it.aspectError }
        ) ?: return fallback("No usable preview candidate was found.")

        val canRequest60 = fpsRange != null
        val durationCanSupport60 = chosen.combinedMinDurationNs?.let {
            it <= FRAME_60_NS
        } == true
        val reason = when {
            !canRequest60 ->
                "This camera does not advertise an AE FPS range containing 60."
            !chosen.allDurationsKnown ->
                "At least one configured output has unknown minimum frame duration; real FPS must be measured."
            !durationCanSupport60 ->
                "The combined output streams report a minimum frame duration too slow for 60 FPS."
            exact60 != null ->
                "A fixed 60-60 AE range is advertised and the configured output durations permit a 60 FPS request."
            else ->
                "An AE range containing 60 is advertised, but it is not a fixed 60-60 range."
        }

        return Selection(
            size = chosen.size,
            fpsRange = fpsRange,
            exact60RangeAvailable = exact60 != null,
            estimatedMaxFps = chosen.estimatedMaxFps,
            combinedMinFrameDurationNs = chosen.combinedMinDurationNs,
            allOutputDurationsKnown = chosen.allDurationsKnown,
            reason = reason
        )
    }

    /**
     * Session parameters are optional. Android only applies keys returned by
     * CameraCharacteristics.getAvailableSessionKeys(). The same FPS range
     * should also be applied to the repeating request.
     */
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

        if (!supported.contains(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE)) {
            return false
        }

        builder.set(CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE, fpsRange)
        return true
    }

    private data class Candidate(
        val size: Size,
        val combinedMinDurationNs: Long?,
        val estimatedMaxFps: Double?,
        val allDurationsKnown: Boolean,
        val aspectError: Float
    )

    private fun safeMinDuration(
        map: StreamConfigurationMap,
        format: Int,
        size: Size
    ): Long = try {
        map.getOutputMinFrameDuration(format, size)
    } catch (_: Exception) {
        0L
    }

    private fun <T : Any> safeMinDuration(
        map: StreamConfigurationMap,
        outputClass: Class<T>,
        size: Size
    ): Long = try {
        map.getOutputMinFrameDuration(outputClass, size)
    } catch (_: Exception) {
        0L
    }

    private fun fallback(reason: String) = Selection(
        size = Size(1280, 720),
        fpsRange = null,
        exact60RangeAvailable = false,
        estimatedMaxFps = null,
        combinedMinFrameDurationNs = null,
        allOutputDurationsKnown = false,
        reason = reason
    )

    private const val FRAME_60_NS = 16_666_667L
    private const val MAX_ASPECT_ERROR = 0.035f
}
