package com.xpanmode.app.prototype

import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat

/**
 * Finds AVC encoders that advertise a requested size / frame-rate combination.
 * This checks encoder capability only; it does not prove Camera2 can supply
 * the same stream or that sustained thermal performance will remain stable.
 */
object VideoEncoderCapabilities {
    data class EncoderOption(
        val name: String,
        val hardwareAccelerated: Boolean,
        val minBitRate: Int,
        val maxBitRate: Int
    )

    fun findAvcEncoders(
        width: Int,
        height: Int,
        fps: Int
    ): List<EncoderOption> {
        require(width > 0 && height > 0 && width % 2 == 0 && height % 2 == 0)
        require(fps > 0)

        return MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos
            .asSequence()
            .filter { it.isEncoder }
            .filter { info ->
                info.supportedTypes.any {
                    it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, ignoreCase = true)
                }
            }
            .mapNotNull { info ->
                try {
                    val caps = info.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC)
                    val video = caps.videoCapabilities ?: return@mapNotNull null
                    if (!video.areSizeAndRateSupported(width, height, fps.toDouble())) {
                        return@mapNotNull null
                    }
                    val bitRates = video.bitrateRange
                    EncoderOption(
                        name = info.name,
                        hardwareAccelerated = info.isHardwareAccelerated,
                        minBitRate = bitRates.lower,
                        maxBitRate = bitRates.upper
                    )
                } catch (_: Exception) {
                    null
                }
            }
            .toList()
    }
}
