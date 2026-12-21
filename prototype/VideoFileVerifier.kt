package com.xpanmode.app.prototype

import android.media.MediaExtractor
import android.media.MediaFormat
import java.io.File
import java.io.IOException

/** Reads the finalized MP4 track again, independently of the muxer's counters. */
object VideoFileVerifier {
    data class Result(
        val frameSamples: Long,
        val firstPtsUs: Long,
        val lastPtsUs: Long,
        val durationUs: Long,
        val averageFps: Double?,
        val width: Int,
        val height: Int
    )

    @Throws(IOException::class)
    fun inspect(file: File): Result {
        require(file.isFile && file.length() > 0L) { "MP4 file is missing or empty." }
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(file.absolutePath)
            var videoTrack = -1
            var videoFormat: MediaFormat? = null
            for (index in 0 until extractor.trackCount) {
                val format = extractor.getTrackFormat(index)
                val mime = format.getString(MediaFormat.KEY_MIME) ?: continue
                if (mime.startsWith("video/")) {
                    videoTrack = index
                    videoFormat = format
                    break
                }
            }
            if (videoTrack < 0 || videoFormat == null) {
                throw IOException("The finalized MP4 has no video track.")
            }
            extractor.selectTrack(videoTrack)
            var count = 0L
            var first = -1L
            var last = -1L
            while (extractor.sampleTrackIndex >= 0) {
                if (extractor.sampleTrackIndex == videoTrack) {
                    val pts = extractor.sampleTime
                    if (pts >= 0L) {
                        if (first < 0L) first = pts
                        if (last >= 0L && pts <= last) {
                            throw IOException("MP4 video sample timestamps are not strictly increasing.")
                        }
                        last = pts
                        count++
                    }
                }
                if (!extractor.advance()) break
            }
            if (count < 2L || first < 0L || last <= first) {
                throw IOException("The MP4 video track contains too few timestamped frames.")
            }
            return Result(
                frameSamples = count,
                firstPtsUs = first,
                lastPtsUs = last,
                durationUs = last - first,
                averageFps = (count - 1L) * 1_000_000.0 / (last - first).toDouble(),
                width = videoFormat.getInteger(MediaFormat.KEY_WIDTH),
                height = videoFormat.getInteger(MediaFormat.KEY_HEIGHT)
            )
        } catch (t: IOException) {
            throw t
        } catch (t: Throwable) {
            throw IOException("Unable to inspect the finalized MP4 video track.", t)
        } finally {
            try { extractor.release() } catch (_: Throwable) {}
        }
    }
}
