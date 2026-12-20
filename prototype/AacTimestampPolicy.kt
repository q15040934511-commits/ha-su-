package com.xpanmode.app.prototype

/**
 * Pure timestamp helpers for mapping audio and camera samples onto one MP4
 * presentation timeline. Audio/camera anchors are captured in the same
 * Android clock domain selected from SENSOR_INFO_TIMESTAMP_SOURCE.
 */
internal object AacTimestampPolicy {
    data class TrackOffsets(
        val cameraFirstTimestampUs: Long,
        val audioStartOffsetUs: Long,
        val videoStartOffsetUs: Long,
        val commonOriginUs: Long
    )

    fun pcmFramesToPresentationTimeUs(frameCount: Long, sampleRate: Int): Long {
        require(frameCount >= 0L) { "PCM frame count cannot be negative." }
        require(sampleRate > 0) { "PCM sample rate must be positive." }
        return frameCount * 1_000_000L / sampleRate
    }

    fun realtimeToMonotonicTimestampNs(
        realtimeTimestampNs: Long,
        realtimeNowNs: Long,
        monotonicNowNs: Long
    ): Long {
        require(realtimeTimestampNs > 0L)
        require(realtimeNowNs > 0L)
        require(monotonicNowNs > 0L)
        return realtimeTimestampNs - (realtimeNowNs - monotonicNowNs)
    }

    fun createTrackOffsets(
        firstAudioTimestampNs: Long,
        firstCameraTimestampNs: Long
    ): TrackOffsets {
        require(firstAudioTimestampNs > 0L) { "Audio timestamp must be positive." }
        require(firstCameraTimestampNs > 0L) { "Camera timestamp must be positive." }

        val audioUs = firstAudioTimestampNs / 1_000L
        val cameraUs = firstCameraTimestampNs / 1_000L
        val originUs = minOf(audioUs, cameraUs)
        return TrackOffsets(
            cameraFirstTimestampUs = cameraUs,
            audioStartOffsetUs = audioUs - originUs,
            videoStartOffsetUs = cameraUs - originUs,
            commonOriginUs = originUs
        )
    }

    fun audioSamplePresentationTimeUs(
        samplePtsUs: Long,
        offsets: TrackOffsets
    ): Long {
        require(samplePtsUs >= 0L)
        return (samplePtsUs + offsets.audioStartOffsetUs).coerceAtLeast(0L)
    }

    fun videoSamplePresentationTimeUs(
        cameraSensorPtsUs: Long,
        offsets: TrackOffsets
    ): Long {
        return (
            cameraSensorPtsUs - offsets.cameraFirstTimestampUs +
                offsets.videoStartOffsetUs
            ).coerceAtLeast(0L)
    }
}
