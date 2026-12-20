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
    fun alignsAudioAndCameraAnchorsOnOneCommonOriginWhenAudioStartsFirst() {
        val offsets = AacTimestampPolicy.createTrackOffsets(
            firstAudioTimestampNs = 990_000_000L,
            firstCameraTimestampNs = 1_000_000_000L
        )
        assertEquals(0L, offsets.audioStartOffsetUs)
        assertEquals(10_000L, offsets.videoStartOffsetUs)
        assertEquals(0L, AacTimestampPolicy.audioSamplePresentationTimeUs(0L, offsets))
        assertEquals(
            10_000L,
            AacTimestampPolicy.videoSamplePresentationTimeUs(1_000_000L, offsets)
        )
        assertEquals(
            1_010_000L,
            AacTimestampPolicy.videoSamplePresentationTimeUs(2_000_000L, offsets)
        )
    }

    @Test
    fun alignsAudioAndCameraAnchorsOnOneCommonOriginWhenCameraStartsFirst() {
        val offsets = AacTimestampPolicy.createTrackOffsets(
            firstAudioTimestampNs = 1_015_000_000L,
            firstCameraTimestampNs = 1_000_000_000L
        )
        assertEquals(15_000L, offsets.audioStartOffsetUs)
        assertEquals(0L, offsets.videoStartOffsetUs)
        assertEquals(15_000L, AacTimestampPolicy.audioSamplePresentationTimeUs(0L, offsets))
        assertEquals(
            0L,
            AacTimestampPolicy.videoSamplePresentationTimeUs(1_000_000L, offsets)
        )
    }

    @Test
    fun convertsRealtimeCameraTimestampToMonotonicClock() {
        assertEquals(
            9_955_000_000L,
            AacTimestampPolicy.realtimeToMonotonicTimestampNs(
                realtimeTimestampNs = 10_005_000_000L,
                realtimeNowNs = 20_000_000_000L,
                monotonicNowNs = 19_950_000_000L
            )
        )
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
