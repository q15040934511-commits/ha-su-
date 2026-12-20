package com.xpanmode.app.prototype

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Surface-input H.264 recorder prototype.
 *
 * Camera2 should add inputSurface to a recording capture session alongside
 * the preview Surface, then target both surfaces from a repeating request.
 * This class owns only the encoder/muxer lifecycle; it does not open the camera.
 *
 * Audio is intentionally omitted in this first prototype. AAC capture/muxing
 * needs a separate synchronized audio pipeline and microphone permission.
 */
class VideoRecorder(
    private val outputFile: File,
    private val width: Int,
    private val height: Int,
    private val fps: Int = 60,
    private val bitRate: Int = 20_000_000,
    private val iFrameIntervalSeconds: Int = 2,
    private val orientationHint: Int = 0
) {
    private var codec: MediaCodec? = null
    private var muxer: MediaMuxer? = null
    private var inputSurface: Surface? = null
    private var worker: Thread? = null
    private var muxerStarted = false
    private var ownsOutputFile = false
    private var videoTrack = -1
    private val stopRequested = AtomicBoolean(false)
    @Volatile private var workerError: Throwable? = null
    @Volatile private var recordingFinished = false

    @Synchronized
    @Throws(IOException::class)
    fun prepare(): Surface {
        check(codec == null) { "Recorder already prepared" }
        require(width > 0 && height > 0 && fps > 0)
        require(width % 2 == 0 && height % 2 == 0) {
            "YUV encoder dimensions must be even"
        }
        require(bitRate > 0) { "bitRate must be positive" }
        require(iFrameIntervalSeconds > 0) { "I-frame interval must be positive" }
        val parent = outputFile.parentFile
        if (parent != null && !parent.exists() && !parent.mkdirs()) {
            throw IOException("Unable to create output directory: ${parent.absolutePath}")
        }

        val format = MediaFormat.createVideoFormat(
            MediaFormat.MIMETYPE_VIDEO_AVC, width, height
        ).apply {
            setInteger(
                MediaFormat.KEY_COLOR_FORMAT,
                MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface
            )
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, iFrameIntervalSeconds)
        }

        require(orientationHint in listOf(0, 90, 180, 270)) {
            "orientationHint must be 0, 90, 180, or 270"
        }
        val codecName = MediaCodecList(MediaCodecList.REGULAR_CODECS)
            .findEncoderForFormat(format)
            ?: throw IOException(
                "No AVC encoder advertises ${width}x${height} at ${fps} FPS."
            )
        val encoder = MediaCodec.createByCodecName(codecName)
        var createdSurface: Surface? = null
        var createdMuxer: MediaMuxer? = null
        try {
            if (!outputFile.createNewFile()) {
                throw IOException("Output file already exists; choose a fresh temporary filename.")
            }
            ownsOutputFile = true
            encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            createdSurface = encoder.createInputSurface()
            createdMuxer = MediaMuxer(
                outputFile.absolutePath,
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            )
            createdMuxer.setOrientationHint(orientationHint)
            encoder.start()
            codec = encoder
            inputSurface = createdSurface
            muxer = createdMuxer
            return createdSurface
        } catch (t: Throwable) {
            try { createdSurface?.release() } catch (_: Exception) {}
            try { createdMuxer?.release() } catch (_: Exception) {}
            try { encoder.release() } catch (_: Exception) {}
            deleteOwnedOutputFile()
            throw t
        }
    }

    @Synchronized
    fun start() {
        check(codec != null) { "Call prepare() first" }
        check(worker == null) { "Recorder already started" }
        stopRequested.set(false)
        recordingFinished = false
        worker = Thread({ drainLoop() }, "xpan-video-encoder").apply { start() }
    }

    /**
     * Stop the camera repeating request before calling stop(), so no new camera
     * buffers are queued while the encoder receives end-of-stream.
     */
    @Synchronized
    fun stop(timeoutMs: Long = 15_000L): File {
        val thread = worker ?: error("Recorder has not started")
        stopRequested.set(true)
        thread.join(timeoutMs)
        check(!thread.isAlive) { "Encoder drain timed out; output may be incomplete" }
        val failure = workerError
        val finished = recordingFinished
        if (failure != null) {
            deleteOwnedOutputFile()
            throw IOException("Video encoding failed", failure)
        }
        if (!finished) {
            deleteOwnedOutputFile()
            throw IOException("Encoder did not finish the MP4 stream")
        }
        if (!outputFile.exists() || outputFile.length() <= 0L) {
            deleteOwnedOutputFile()
            throw IOException("MP4 output was not created or is empty.")
        }
        // Keep the encoder Surface and codec alive until the Camera2 session
        // that targets this Surface has reported onClosed().
        return outputFile
    }

    private fun drainLoop() {
        val encoder = codec ?: return
        val info = MediaCodec.BufferInfo()
        var eos = false
        var eosSignaled = false
        var eosDeadlineNs = 0L
        try {
            while (!eos) {
                if (stopRequested.get() && !eosSignaled) {
                    encoder.signalEndOfInputStream()
                    eosSignaled = true
                    eosDeadlineNs = System.nanoTime() + EOS_TIMEOUT_NS
                }

                if (eosSignaled && System.nanoTime() > eosDeadlineNs) {
                    throw IOException("Timed out waiting for encoder end-of-stream.")
                }

                val index = encoder.dequeueOutputBuffer(info, 10_000L)
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (!stopRequested.get()) continue
                    }
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        check(!muxerStarted) { "Encoder output format changed twice" }
                        val format = encoder.outputFormat
                        videoTrack = muxer!!.addTrack(format)
                        muxer!!.start()
                        muxerStarted = true
                    }
                    index >= 0 -> {
                        val buffer = encoder.getOutputBuffer(index)
                            ?: error("Encoder returned a null output buffer")
                        val isCodecConfig =
                            (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) != 0
                        if (info.size > 0 && !isCodecConfig) {
                            check(muxerStarted) { "Encoded data arrived before muxer start" }
                            buffer.position(info.offset)
                            buffer.limit(info.offset + info.size)
                            muxer!!.writeSampleData(videoTrack, buffer, info)
                        }
                        eos = (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0
                        encoder.releaseOutputBuffer(index, false)
                    }
                }
            }
            if (muxerStarted) {
                muxer!!.stop()
                muxerStarted = false
            }
            recordingFinished = true
        } catch (t: Throwable) {
            workerError = t
        }
    }

    /**
     * Release the encoder Surface only after the Camera2 session that targeted
     * it has completed its close callback. stop() finalizes the MP4 but keeps
     * this Surface alive until this method is called.
     */
    @Synchronized
    fun releaseAfterSessionClosed() {
        check(recordingFinished) {
            "The encoder stream must reach EOS before normal resource release."
        }
        check(worker?.isAlive != true) {
            "Encoder worker is still active; refusing to release resources concurrently."
        }
        releaseResources()
    }

    @Synchronized
    fun abort() {
        stopRequested.set(true)
        try { worker?.join(15_000L) } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        check(worker?.isAlive != true) {
            "Encoder worker is still active; refusing to release resources concurrently"
        }
        val keepCompletedOutput = recordingFinished && workerError == null
        releaseResources()
        if (!keepCompletedOutput) deleteOwnedOutputFile()
    }

    @Synchronized
    private fun releaseResources() {
        try { inputSurface?.release() } catch (_: Exception) {}
        inputSurface = null
        try { codec?.stop() } catch (_: Exception) {}
        try { codec?.release() } catch (_: Exception) {}
        codec = null
        try {
            if (muxerStarted) muxer?.stop()
        } catch (_: Exception) {}
        try { muxer?.release() } catch (_: Exception) {}
        muxer = null
        worker = null
    }

    private fun deleteOwnedOutputFile() {
        if (!ownsOutputFile) return
        try { outputFile.delete() } catch (_: Exception) {}
        ownsOutputFile = false
    }

    fun inputSurface(): Surface =
        inputSurface ?: error("Call prepare() before requesting the input Surface")

    private companion object {
        const val EOS_TIMEOUT_NS = 10_000_000_000L
    }
}
