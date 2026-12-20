package com.xpanmode.app.prototype

import android.content.Context
import android.hardware.camera2.CameraMetadata
import android.os.Build
import android.os.SystemClock
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import java.io.File
import java.io.IOException

/**
 * Encodes the Camera2 Surface as H.264 and microphone PCM as AAC-LC.
 *
 * Both encoded tracks are written by one muxer-drain thread. The muxer starts
 * only after both output formats are available, and encoded samples are kept
 * briefly in memory until that point. AAC and camera timestamps are converted
 * to a common media origin using the camera-selected system clock domain.
 */
class VideoRecorder(
    private val context: Context,
    private val outputFile: File,
    private val width: Int,
    private val height: Int,
    private val fps: Int = 60,
    private val bitRate: Int = 20_000_000,
    private val iFrameIntervalSeconds: Int = 2,
    private val orientationHint: Int = 0,
    private val cameraTimestampSource: Int = CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN,
    private val useSensorTimestampBase: Boolean =
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU,
    private val onAudioError: (Throwable) -> Unit = {}
) {
    private data class PendingSample(
        val track: Int,
        val bytes: ByteArray,
        val presentationTimeUs: Long,
        val flags: Int
    )

    data class EncodedVideoStats(
        val sampleCount: Long,
        val firstPtsUs: Long?,
        val lastPtsUs: Long?,
        val effectiveFps: Double?,
        val p50FrameIntervalMs: Double?,
        val p95FrameIntervalMs: Double?,
        val droppedIntervals: Long,
        val targetFps: Int
    )

    private var videoCodec: MediaCodec? = null
    private var audioCapture: AacAudioCapture? = null
    private var muxer: MediaMuxer? = null
    private var inputSurface: Surface? = null
    private var worker: Thread? = null
    private var muxerStarted = false
    private var ownsOutputFile = false
    private var videoTrack = -1
    private var audioTrack = -1
    private var videoFormatReady = false
    private var audioFormatReady = false
    @Volatile private var audioCaptureStarted = false
    private val pendingSamples = ArrayList<PendingSample>()
    private val stopRequested = java.util.concurrent.atomic.AtomicBoolean(false)

    @Volatile private var workerError: Throwable? = null
    @Volatile private var recordingFinished = false
    @Volatile private var audioFailureReported = false
    @Volatile private var firstAudioCaptureTimestampNs: Long? = null
    @Volatile private var firstCameraCaptureTimestampNs: Long? = null
    private var trackOffsets: AacTimestampPolicy.TrackOffsets? = null
    private var lastVideoSourcePtsUs = -1L
    private var lastAudioSourcePtsUs = -1L
    private var lastMuxedVideoPtsUs = -1L
    private var lastMuxedAudioPtsUs = -1L
    private var encodedVideoSampleCount = 0L
    private var firstEncodedVideoPtsUs: Long? = null
    private var lastEncodedVideoPtsUs: Long? = null
    private val encodedVideoIntervalsUs = java.util.ArrayDeque<Long>()
    private var encodedDroppedIntervals = 0L

    @Synchronized
    @Throws(IOException::class)
    fun prepare(): Surface {
        check(videoCodec == null) { "Recorder already prepared." }
        require(width > 0 && height > 0 && fps > 0)
        require(width % 2 == 0 && height % 2 == 0) {
            "Video encoder dimensions must be even."
        }
        require(bitRate > 0) { "Video bitrate must be positive." }
        require(iFrameIntervalSeconds > 0) { "I-frame interval must be positive." }
        require(orientationHint in listOf(0, 90, 180, 270)) {
            "orientationHint must be 0, 90, 180, or 270."
        }

        val parent = outputFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("Unable to create output directory: ${parent.absolutePath}")
        }
        if (!outputFile.createNewFile()) {
            throw IOException("Output file already exists; choose a fresh temporary filename.")
        }
        ownsOutputFile = true

        var createdVideoCodec: MediaCodec? = null
        var createdAudioCapture: AacAudioCapture? = null
        var createdSurface: Surface? = null
        var createdMuxer: MediaMuxer? = null

        try {
            val format = MediaFormat.createVideoFormat(
                MediaFormat.MIMETYPE_VIDEO_AVC,
                width,
                height
            ).apply {
                setInteger(
                    MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
                )
                setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, iFrameIntervalSeconds)
            }

            val codecName = MediaCodecList(MediaCodecList.REGULAR_CODECS)
                .findEncoderForFormat(format)
                ?: throw IOException(
                    "No AVC encoder advertises ${width}x${height} at ${fps} FPS."
                )

            createdVideoCodec = MediaCodec.createByCodecName(codecName)
            createdAudioCapture = AacAudioCapture(
                context = context,
                cameraTimestampSource = cameraTimestampSource,
                useSensorTimestampBase = useSensorTimestampBase
            )
            createdVideoCodec.configure(
                format,
                null,
                null,
                MediaCodec.CONFIGURE_FLAG_ENCODE
            )
            createdSurface = createdVideoCodec.createInputSurface()
            createdMuxer = MediaMuxer(
                outputFile.absolutePath,
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            )
            createdMuxer.setOrientationHint(orientationHint)
            createdVideoCodec.start()

            videoCodec = createdVideoCodec
            audioCapture = createdAudioCapture
            inputSurface = createdSurface
            muxer = createdMuxer
            return createdSurface
        } catch (t: Throwable) {
            try { createdSurface?.release() } catch (_: Exception) {}
            try { createdMuxer?.release() } catch (_: Exception) {}
            try { createdAudioCapture?.release() } catch (_: Exception) {}
            try { createdVideoCodec?.stop() } catch (_: Exception) {}
            try { createdVideoCodec?.release() } catch (_: Exception) {}
            deleteOwnedOutputFile()
            throw t
        }
    }

    /** Starts the shared output-drain thread before Camera2 starts producing frames. */
    @Synchronized
    fun start() {
        check(videoCodec != null) { "Call prepare() first." }
        check(worker == null) { "Recorder already started." }
        stopRequested.set(false)
        recordingFinished = false
        workerError = null
        worker = Thread({ drainLoop() }, "xpan-avc-aac-muxer").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Starts microphone input immediately after Camera2 has accepted its
     * repeating video request, keeping audio startup close to the first frame.
     */
    @Synchronized
    fun startAudioCapture() {
        check(worker != null) { "Call start() before starting audio capture." }
        check(!audioCaptureStarted) { "Audio capture already started." }
        val capture = audioCapture ?: error("AAC capture was not prepared.")
        capture.start(
            onFailure = { error ->
                if (!audioFailureReported) {
                    audioFailureReported = true
                    try { onAudioError(error) } catch (_: Exception) {}
                }
            },
            onFirstAudioTimestamp = { timestampNs ->
                if (firstAudioCaptureTimestampNs == null) {
                    firstAudioCaptureTimestampNs = timestampNs
                }
            }
        )
        audioCaptureStarted = true
    }

    /**
     * Receives Camera2's first capture timestamp. It and the audio timestamp
     * are both mapped to the clock domain selected by camera characteristics.
     */
    fun setFirstCameraCaptureTimestampNs(timestampNs: Long) {
        require(timestampNs > 0L) { "Camera sensor timestamp must be positive." }
        if (firstCameraCaptureTimestampNs == null) {
            val alignedTimestampNs = if (
                !useSensorTimestampBase &&
                cameraTimestampSource == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
            ) {
                AacTimestampPolicy.realtimeToMonotonicTimestampNs(
                    realtimeTimestampNs = timestampNs,
                    realtimeNowNs = SystemClock.elapsedRealtimeNanos(),
                    monotonicNowNs = System.nanoTime()
                )
            } else {
                timestampNs
            }
            firstCameraCaptureTimestampNs = alignedTimestampNs
        }
    }

    /**
     * Call only after Camera2 stops sending frames. Microphone capture is
     * stopped and AAC EOS queued before the video encoder receives EOS.
     */
    @Synchronized
    @Throws(IOException::class)
    fun stop(timeoutMs: Long = 25_000L): File {
        val thread = worker ?: error("Recorder has not been started.")
        if (audioCaptureStarted) {
            audioCapture?.stopAndSignalEndOfStream()
        }
        stopRequested.set(true)
        joinDrainThread(thread, timeoutMs)

        val failure = workerError
        if (failure != null) {
            deleteOwnedOutputFile()
            throw IOException("Audio/video encoding failed.", failure)
        }
        if (!recordingFinished) {
            deleteOwnedOutputFile()
            throw IOException("The audio/video MP4 stream did not reach end-of-stream.")
        }
        if (!outputFile.isFile || outputFile.length() <= 0L) {
            deleteOwnedOutputFile()
            throw IOException("The MP4 output was not created or is empty.")
        }
        return outputFile
    }

    private fun drainLoop() {
        val video = videoCodec ?: return
        val audio = audioCapture?.encoder ?: return
        val videoInfo = MediaCodec.BufferInfo()
        val audioInfo = MediaCodec.BufferInfo()
        var videoEos = false
        var audioEos = false
        var videoEosSignaled = false

        try {
            while (!videoEos || (audioCaptureStarted && !audioEos)) {
                startMuxerWhenReady()
                if (stopRequested.get() && !videoEosSignaled) {
                    video.signalEndOfInputStream()
                    videoEosSignaled = true
                }

                audioCapture?.failure?.let { throw IOException("AAC input failed.", it) }

                val videoIndex = video.dequeueOutputBuffer(videoInfo, VIDEO_DEQUEUE_TIMEOUT_US)
                when {
                    videoIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        check(!videoFormatReady) { "H.264 output format changed more than once." }
                        videoTrack = muxer!!.addTrack(video.outputFormat)
                        videoFormatReady = true
                        startMuxerWhenReady()
                    }
                    videoIndex >= 0 -> {
                        val isConfig = (videoInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (videoInfo.size > 0 && !isConfig) {
                            val buffer = video.getOutputBuffer(videoIndex)
                                ?: throw IOException("H.264 encoder returned a null output buffer.")
                            val bytes = copyBuffer(buffer, videoInfo)
                            val pts = normalizeVideoPresentationTime(videoInfo.presentationTimeUs)
                            writeOrQueueSample(videoTrack, bytes, pts, videoInfo.flags)
                        }
                        videoEos =
                            (videoInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        video.releaseOutputBuffer(videoIndex, false)
                    }
                }

                if (audioCaptureStarted && !audioEos) {
                    val audioIndex = audio.dequeueOutputBuffer(audioInfo, AUDIO_DEQUEUE_TIMEOUT_US)
                    when {
                        audioIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            check(!audioFormatReady) {
                                "AAC output format changed more than once."
                            }
                            audioTrack = muxer!!.addTrack(audio.outputFormat)
                            audioFormatReady = true
                            startMuxerWhenReady()
                        }
                        audioIndex >= 0 -> {
                            val isConfig =
                                (audioInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                            if (audioInfo.size > 0 && !isConfig) {
                                val buffer = audio.getOutputBuffer(audioIndex)
                                    ?: throw IOException("AAC encoder returned a null output buffer.")
                                val bytes = copyBuffer(buffer, audioInfo)
                                val pts = normalizeAudioPresentationTime(audioInfo.presentationTimeUs)
                                writeOrQueueSample(audioTrack, bytes, pts, audioInfo.flags)
                            }
                            audioEos =
                                (audioInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                            audio.releaseOutputBuffer(audioIndex, false)
                        }
                    }
                }
            }

            check(muxerStarted) { "MP4 muxer never received both encoded output formats." }
            muxer!!.stop()
            muxerStarted = false
            recordingFinished = true
        } catch (t: Throwable) {
            workerError = t
        }
    }

    private fun copyBuffer(
        buffer: java.nio.ByteBuffer,
        info: MediaCodec.BufferInfo
    ): ByteArray {
        val duplicate = buffer.duplicate()
        duplicate.position(info.offset)
        duplicate.limit(info.offset + info.size)
        return ByteArray(info.size).also { duplicate.get(it) }
    }

    private fun normalizeVideoPresentationTime(sourcePtsUs: Long): Long {
        val monotonic = sourcePtsUs.coerceAtLeast(lastVideoSourcePtsUs + 1L)
        lastVideoSourcePtsUs = monotonic
        return monotonic
    }

    private fun normalizeAudioPresentationTime(sourcePtsUs: Long): Long {
        val monotonic = sourcePtsUs.coerceAtLeast(lastAudioSourcePtsUs + 1L)
        lastAudioSourcePtsUs = monotonic
        return monotonic
    }

    private fun normalizedSamplePresentationTimeUs(sample: PendingSample): Long {
        val offsets = trackOffsets ?: throw IOException(
            "Audio and camera timestamp anchors are not both available."
        )
        return when (sample.track) {
            videoTrack -> AacTimestampPolicy.videoSamplePresentationTimeUs(
                sample.presentationTimeUs,
                offsets
            )
            audioTrack -> AacTimestampPolicy.audioSamplePresentationTimeUs(
                sample.presentationTimeUs,
                offsets
            )
            else -> throw IOException("Unknown MP4 track ID: ${sample.track}.")
        }
    }

    private fun writeOrQueueSample(
        track: Int,
        bytes: ByteArray,
        presentationTimeUs: Long,
        flags: Int
    ) {
        if (track < 0) throw IOException("An encoded sample has no muxer track.")
        if (!muxerStarted) {
            pendingSamples += PendingSample(track, bytes, presentationTimeUs, flags)
            return
        }
        writeSample(PendingSample(track, bytes, presentationTimeUs, flags))
    }

    private fun startMuxerWhenReady() {
        if (muxerStarted || !videoFormatReady || !audioFormatReady) return
        val audioAnchor = firstAudioCaptureTimestampNs ?: return
        val cameraAnchor = firstCameraCaptureTimestampNs ?: return
        trackOffsets = AacTimestampPolicy.createTrackOffsets(
            firstAudioTimestampNs = audioAnchor,
            firstCameraTimestampNs = cameraAnchor
        )

        muxer!!.start()
        muxerStarted = true

        val ordered = pendingSamples.sortedBy(::normalizedSamplePresentationTimeUs)
        pendingSamples.clear()
        ordered.forEach(::writeSample)
    }

    private fun writeSample(sample: PendingSample) {
        val targetPtsUs = normalizedSamplePresentationTimeUs(sample)
        val monotonicPtsUs = when (sample.track) {
            videoTrack -> targetPtsUs.coerceAtLeast(lastMuxedVideoPtsUs + 1L).also {
                lastMuxedVideoPtsUs = it
            }
            audioTrack -> targetPtsUs.coerceAtLeast(lastMuxedAudioPtsUs + 1L).also {
                lastMuxedAudioPtsUs = it
            }
            else -> throw IOException("Unknown MP4 track ID: ${sample.track}.")
        }
        val buffer = java.nio.ByteBuffer.wrap(sample.bytes)
        val info = MediaCodec.BufferInfo().apply {
            set(0, sample.bytes.size, monotonicPtsUs, sample.flags)
        }
        muxer!!.writeSampleData(sample.track, buffer, info)
        if (sample.track == videoTrack) recordEncodedVideoSample(monotonicPtsUs)
    }

    @Synchronized
    private fun recordEncodedVideoSample(presentationTimeUs: Long) {
        val previous = lastEncodedVideoPtsUs
        if (firstEncodedVideoPtsUs == null) firstEncodedVideoPtsUs = presentationTimeUs
        if (previous != null && presentationTimeUs > previous) {
            val interval = presentationTimeUs - previous
            encodedVideoIntervalsUs.addLast(interval)
            while (encodedVideoIntervalsUs.size > 3000) encodedVideoIntervalsUs.removeFirst()
            val targetIntervalUs = 1_000_000.0 / fps.toDouble()
            if (interval > targetIntervalUs * 1.5) encodedDroppedIntervals++
        }
        lastEncodedVideoPtsUs = presentationTimeUs
        encodedVideoSampleCount++
    }

    @Synchronized
    fun getEncodedVideoStats(): EncodedVideoStats {
        val intervals = encodedVideoIntervalsUs.toList().sorted()
        fun percentile(fraction: Double): Double? {
            if (intervals.isEmpty()) return null
            val index = ((intervals.size - 1) * fraction).toInt().coerceIn(0, intervals.lastIndex)
            return intervals[index] / 1000.0
        }
        return EncodedVideoStats(
            sampleCount = encodedVideoSampleCount,
            firstPtsUs = firstEncodedVideoPtsUs,
            lastPtsUs = lastEncodedVideoPtsUs,
            effectiveFps = VideoControlPolicy.effectiveFps(
                encodedVideoSampleCount,
                firstEncodedVideoPtsUs,
                lastEncodedVideoPtsUs
            ),
            p50FrameIntervalMs = percentile(0.50),
            p95FrameIntervalMs = percentile(0.95),
            droppedIntervals = encodedDroppedIntervals,
            targetFps = fps
        )
    }

    private fun joinDrainThread(thread: Thread, timeoutMs: Long) {
        try {
            thread.join(timeoutMs)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Interrupted while waiting for the MP4 encoder to finish.")
        }
        if (thread.isAlive) {
            throw IOException("Timed out waiting for H.264/AAC output drain.")
        }
    }

    /**
     * The Camera2 recording session must report onClosed() before this is
     * called, because it still owns a reference to the encoder input Surface.
     */
    @Synchronized
    fun releaseAfterSessionClosed() {
        check(recordingFinished) {
            "Both encoded tracks must reach EOS before normal resource release."
        }
        check(worker?.isAlive != true) {
            "The muxer worker is still active; refusing concurrent release."
        }
        releaseResources()
    }

    /**
     * Discards a failed or cancelled recording. Unlike normal completion,
     * abort always deletes the temporary file owned by this recorder.
     */
    @Synchronized
    fun abort() {
        try {
            if (audioCaptureStarted) audioCapture?.stopAndSignalEndOfStream()
        } catch (_: Exception) {
            // Continue teardown; the output will be discarded below.
        }
        stopRequested.set(true)
        val thread = worker
        if (thread != null) {
            try { thread.join(15_000L) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            }
            check(!thread.isAlive) {
                "The muxer worker is still active; refusing concurrent release."
            }
        }
        releaseResources()
        deleteOwnedOutputFile()
    }

    @Synchronized
    private fun releaseResources() {
        try { inputSurface?.release() } catch (_: Exception) {}
        inputSurface = null
        try { audioCapture?.release() } catch (_: Exception) {}
        audioCapture = null
        try { videoCodec?.stop() } catch (_: Exception) {}
        try { videoCodec?.release() } catch (_: Exception) {}
        videoCodec = null
        try {
            if (muxerStarted) muxer?.stop()
        } catch (_: Exception) {}
        try { muxer?.release() } catch (_: Exception) {}
        muxer = null
        worker = null
        pendingSamples.clear()
        audioCaptureStarted = false
    }

    private fun deleteOwnedOutputFile() {
        if (!ownsOutputFile) return
        try { outputFile.delete() } catch (_: Exception) {}
        ownsOutputFile = false
    }

    fun inputSurface(): Surface =
        inputSurface ?: error("Call prepare() before requesting the encoder Surface.")

    private companion object {
        const val VIDEO_DEQUEUE_TIMEOUT_US = 10_000L
        const val AUDIO_DEQUEUE_TIMEOUT_US = 0L
    }
}
