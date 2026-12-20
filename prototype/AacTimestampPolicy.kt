package com.xpanmode.app.prototype

/**
 * Pure AAC input timestamp conversion, isolated so its arithmetic is covered
 * by JVM tests without requiring microphone hardware.
 */
internal object AacTimestampPolicy {
    fun pcmFramesToPresentationTimeUs(frameCount: Long, sampleRate: Int): Long {
        require(frameCount >= 0L) { "PCM frame count cannot be negative." }
        require(sampleRate > 0) { "PCM sample rate must be positive." }
        return frameCount * 1_000_000L / sampleRate
    }
}
