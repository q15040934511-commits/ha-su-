package com.xpanmode.app.prototype

import kotlin.math.ceil

/**
 * Pure policies shared by the active Camera2 video session and JVM tests.
 * Original flash values: 0=OFF, 1=PHOTO AUTO/pulse, 2=continuous Torch.
 */
object VideoControlPolicy {
    const val FLASH_OFF = 0
    const val FLASH_PHOTO_AUTO = 1
    const val FLASH_TORCH = 2

    /** A photo flash pulse must never become a continuous video light. */
    fun shouldEnableTorch(originalFlashMode: Int, flashAvailable: Boolean): Boolean =
        flashAvailable && originalFlashMode == FLASH_TORCH

    fun hasExactFpsRange(ranges: Iterable<Pair<Int, Int>>, targetFps: Int): Boolean {
        if (targetFps <= 0) return false
        return ranges.any { (lower, upper) -> lower == targetFps && upper == targetFps }
    }

    /** A bounded variable range may target 30fps, but must not extend above it. */
    fun hasRangeCappedAt(ranges: Iterable<Pair<Int, Int>>, targetFps: Int): Boolean {
        if (targetFps <= 0) return false
        return ranges.any { (lower, upper) -> lower <= targetFps && upper == targetFps }
    }

    /** Every simultaneous camera output must advertise a compatible duration. */
    fun frameDurationSupports(targetFps: Int, vararg minFrameDurationsNs: Long): Boolean {
        if (targetFps <= 0 || minFrameDurationsNs.isEmpty()) return false
        val frameBudgetNs = ceil(1_000_000_000.0 / targetFps).toLong()
        return minFrameDurationsNs.all { it > 0L && it <= frameBudgetNs }
    }

    fun effectiveFps(
        sampleCount: Long,
        firstPresentationTimeUs: Long?,
        lastPresentationTimeUs: Long?
    ): Double? {
        if (sampleCount < 2L) return null
        val first = firstPresentationTimeUs ?: return null
        val last = lastPresentationTimeUs ?: return null
        val elapsedUs = last - first
        if (elapsedUs <= 0L) return null
        return (sampleCount - 1L) * 1_000_000.0 / elapsedUs.toDouble()
    }
}
