package com.xpanmode.app.prototype

import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Test

class AacTimestampPolicyTest {
    @Test
    fun converts48KhzPcmFramesToMicroseconds() {
        assertEquals(10_000L, AacTimestampPolicy.pcmFramesToPresentationTimeUs(480L, 48_000))
        assertEquals(21_333L, AacTimestampPolicy.pcmFramesToPresentationTimeUs(1_024L, 48_000))
        assertEquals(1_000_000L, AacTimestampPolicy.pcmFramesToPresentationTimeUs(48_000L, 48_000))
    }

    @Test
    fun rejectsInvalidAudioTimelineInput() {
        try {
            AacTimestampPolicy.pcmFramesToPresentationTimeUs(-1L, 48_000)
            fail("Negative PCM frame counts must be rejected.")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }

        try {
            AacTimestampPolicy.pcmFramesToPresentationTimeUs(1L, 0)
            fail("Zero sample rate must be rejected.")
        } catch (_: IllegalArgumentException) {
            // Expected.
        }
    }
}
