package com.xpanmode.app.prototype

import android.annotation.SuppressLint
import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaRecorder
import android.hardware.camera2.CameraMetadata
import android.os.SystemClock
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min

/**
 * Captures microphone PCM and feeds an AAC-LC encoder.
 *
 * Input timestamps are derived from the number of captured PCM frames, not
 * thread scheduling time, so AAC samples have a monotonic media timeline.
 * The owning VideoRecorder drains the encoder output into the shared MP4 muxer.
 */
@SuppressLint("MissingPermission")
internal class AacAudioCapture(
    context: Context,
    val sampleRate: Int = DEFAULT_SAMPLE_RATE,
    val channelCount: Int = 1,
    val bitRate: Int = DEFAULT_BIT_RATE,
    private val cameraTimestampSource: Int = CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_UNKNOWN,
    private val useSensorTimestampBase: Boolean
) {
    val encoder: MediaCodec

    private val audioRecord: AudioRecord
    private val stopRequested = AtomicBoolean(false)

    @Volatile
    var started: Boolean = false
        private set

    @Volatile
    var failure: Throwable? = null
        private set

    private var inputThread: Thread? = null

    init {
        require(sampleRate > 0)
        require(channelCount == 1 || channelCount == 2)
        require(bitRate > 0)
        check(
            context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED
        ) {
            "RECORD_AUDIO permission is required before initializing the microphone."
        }

        val channelMask = if (channelCount == 1) {
            AudioFormat.CHANNEL_IN_MONO
        } else {
            AudioFormat.CHANNEL_IN_STEREO
        }
        val minBufferBytes = AudioRecord.getMinBufferSize(
            sampleRate,
            channelMask,
            AudioFormat.ENCODING_PCM_16BIT
        )
        if (minBufferBytes <= 0) {
            throw IOException("AudioRecord does not support the requested PCM input format.")
        }

        val recordBufferBytes = maxOf(minBufferBytes * 2, sampleRate * channelCount * 2 / 5)
        audioRecord = AudioRecord.Builder()
            .setAudioSource(MediaRecorder.AudioSource.CAMCORDER)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(channelMask)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .build()
            )
            .setBufferSizeInBytes(recordBufferBytes)
            .build()

        if (audioRecord.state != AudioRecord.STATE_INITIALIZED) {
            audioRecord.release()
            throw IOException("AudioRecord could not be initialized.")
        }

        val format = MediaFormat.createAudioFormat(
            MediaFormat.MIMETYPE_AUDIO_AAC,
            sampleRate,
            channelCount
        ).apply {
            setInteger(
                MediaFormat.KEY_AAC_PROFILE,
                MediaCodecInfo.CodecProfileLevel.AACObjectLC
            )
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, PCM_CHUNK_BYTES)
        }

        try {
            encoder = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            try {
                encoder.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            } catch (t: Throwable) {
                encoder.release()
                throw t
            }
        } catch (t: Throwable) {
            audioRecord.release()
            throw t
        }
    }

    @Synchronized
    fun start(
        onFailure: (Throwable) -> Unit,
        onFirstAudioTimestamp: (Long) -> Unit
    ) {
        check(!started) { "AAC audio capture has already started." }
        stopRequested.set(false)
        failure = null

        encoder.start()
        try {
            audioRecord.startRecording()
            check(audioRecord.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                "AudioRecord did not enter the recording state."
            }
        } catch (t: Throwable) {
            try { audioRecord.stop() } catch (_: Exception) {}
            try { encoder.stop() } catch (_: Exception) {}
            throw t
        }

        started = true
        inputThread = Thread(
            { captureLoop(onFailure, onFirstAudioTimestamp) },
            "camera-aac-input"
        ).apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Requests the PCM reader to stop and waits until it queues AAC EOS.
     * Must run before the shared encoder-drain thread is joined.
     */
    @Synchronized
    @Throws(IOException::class)
    fun stopAndSignalEndOfStream() {
        if (!started) return
        stopRequested.set(true)
        // AudioRecord.read(READ_BLOCKING) otherwise waits until another block
        // arrives. stop() unblocks the reader so it can queue AAC EOS promptly.
        try { audioRecord.stop() } catch (_: Exception) {}

        val thread = inputThread
        if (thread != null) {
            try {
                thread.join(INPUT_STOP_TIMEOUT_MS)
                if (thread.isAlive) {
                    thread.join(INPUT_STOP_FALLBACK_MS)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IOException("Interrupted while stopping microphone capture.")
            }
            if (thread.isAlive) {
                throw IOException("Microphone capture thread did not stop.")
            }
        }
        inputThread = null

        failure?.let { throw IOException("AAC microphone capture failed.", it) }
    }

    private fun captureLoop(
        onFailure: (Throwable) -> Unit,
        onFirstAudioTimestamp: (Long) -> Unit
    ) {
        val pcm = ByteArray(PCM_CHUNK_BYTES)
        var capturedFrames = 0L
        var eosQueued = false

        try {
            while (!stopRequested.get()) {
                val inputIndex = encoder.dequeueInputBuffer(INPUT_DEQUEUE_TIMEOUT_US)
                if (inputIndex < 0) continue

                val inputBuffer = encoder.getInputBuffer(inputIndex)
                    ?: throw IOException("AAC encoder returned a null input buffer.")
                inputBuffer.clear()

                val requestedBytes = min(pcm.size, inputBuffer.remaining()) and -2
                val bytesRead = audioRecord.read(
                    pcm,
                    0,
                    requestedBytes,
                    AudioRecord.READ_BLOCKING
                )

                if (bytesRead < 0) {
                    if (stopRequested.get()) {
                        encoder.queueInputBuffer(
                            inputIndex,
                            0,
                            0,
                            framesToPresentationTimeUs(capturedFrames),
                            MediaCodec.BUFFER_FLAG_END_OF_STREAM
                        )
                        eosQueued = true
                        return
                    }
                    encoder.queueInputBuffer(
                        inputIndex,
                        0,
                        0,
                        framesToPresentationTimeUs(capturedFrames),
                        0
                    )
                    throw IOException("AudioRecord.read failed with code $bytesRead.")
                }

                val alignedBytes = bytesRead and -2
                if (alignedBytes == 0) {
                    encoder.queueInputBuffer(
                        inputIndex,
                        0,
                        0,
                        framesToPresentationTimeUs(capturedFrames),
                        0
                    )
                    continue
                }

                val chunkFrames = alignedBytes / (2L * channelCount)
                if (capturedFrames == 0L) {
                    try {
                        onFirstAudioTimestamp(estimateFirstCapturedFrameTimestampNs(chunkFrames))
                    } catch (t: Throwable) {
                        failure = t
                        try { onFailure(t) } catch (_: Exception) {}
                        throw t
                    }
                }

                inputBuffer.put(pcm, 0, alignedBytes)
                encoder.queueInputBuffer(
                    inputIndex,
                    0,
                    alignedBytes,
                    framesToPresentationTimeUs(capturedFrames),
                    0
                )
                capturedFrames += chunkFrames
            }
        } catch (t: Throwable) {
            failure = t
            try { onFailure(t) } catch (_: Exception) {}
        } finally {
            try { audioRecord.stop() } catch (_: Exception) {}
            if (!eosQueued) {
                try {
                    queueEndOfStream(capturedFrames)
                } catch (t: Throwable) {
                    if (failure == null) {
                        failure = t
                        try { onFailure(t) } catch (_: Exception) {}
                    }
                }
            }
        }
    }

    /**
     * Maps the first PCM frame into the clock domain used by Camera2 sensor
     * timestamps. REALTIME cameras use BOOTTIME; UNKNOWN cameras use the
     * MONOTONIC clock, as specified by the Android Camera2 timestamp contract.
     */
    private fun estimateFirstCapturedFrameTimestampNs(framesRead: Long): Long {
        val audioTimestamp = AudioTimestamp()
        val timeBase = if (
            useSensorTimestampBase &&
            cameraTimestampSource == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
        ) {
            AudioTimestamp.TIMEBASE_BOOTTIME
        } else {
            AudioTimestamp.TIMEBASE_MONOTONIC
        }

        val timestampResult = try {
            audioRecord.getTimestamp(audioTimestamp, timeBase)
        } catch (_: Throwable) {
            AudioRecord.ERROR_INVALID_OPERATION
        }

        if (timestampResult == AudioRecord.SUCCESS && audioTimestamp.framePosition >= framesRead) {
            val framesAfterRead = audioTimestamp.framePosition - framesRead
            return audioTimestamp.nanoTime -
                framesAfterRead * 1_000_000_000L / sampleRate
        }

        // Fallback for devices that do not return an AudioTimestamp yet.
        // Keep the fallback in the camera sensor's expected clock domain.
        val nowNs = if (
            useSensorTimestampBase &&
            cameraTimestampSource == CameraMetadata.SENSOR_INFO_TIMESTAMP_SOURCE_REALTIME
        ) {
            SystemClock.elapsedRealtimeNanos()
        } else {
            SystemClock.uptimeMillis() * 1_000_000L
        }
        return nowNs - framesRead * 1_000_000_000L / sampleRate
    }

    private fun queueEndOfStream(capturedFrames: Long) {
        val deadline = System.nanoTime() + EOS_QUEUE_TIMEOUT_NS
        while (System.nanoTime() < deadline) {
            val inputIndex = encoder.dequeueInputBuffer(INPUT_DEQUEUE_TIMEOUT_US)
            if (inputIndex < 0) continue
            encoder.queueInputBuffer(
                inputIndex,
                0,
                0,
                framesToPresentationTimeUs(capturedFrames),
                MediaCodec.BUFFER_FLAG_END_OF_STREAM
            )
            return
        }
        throw IOException("Timed out while queueing AAC end-of-stream.")
    }

    private fun framesToPresentationTimeUs(frames: Long): Long {
        return AacTimestampPolicy.pcmFramesToPresentationTimeUs(frames, sampleRate)
    }

    @Synchronized
    fun release() {
        stopRequested.set(true)
        val thread = inputThread
        if (thread?.isAlive == true) {
            try { audioRecord.stop() } catch (_: Exception) {}
            try { thread.join(INPUT_RELEASE_TIMEOUT_MS) } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IllegalStateException("Interrupted while releasing microphone capture.")
            }
            check(!thread.isAlive) {
                "Refusing to release AAC resources while microphone input is still active."
            }
        }
        inputThread = null
        started = false
        try { audioRecord.release() } catch (_: Exception) {}
        try { encoder.stop() } catch (_: Exception) {}
        try { encoder.release() } catch (_: Exception) {}
    }

    companion object {
        const val DEFAULT_SAMPLE_RATE = 48_000
        const val DEFAULT_BIT_RATE = 128_000
        private const val PCM_CHUNK_BYTES = 8_192
        private const val INPUT_DEQUEUE_TIMEOUT_US = 10_000L
        private const val INPUT_STOP_TIMEOUT_MS = 2_000L
        private const val INPUT_STOP_FALLBACK_MS = 1_000L
        private const val INPUT_RELEASE_TIMEOUT_MS = 5_000L
        private const val EOS_QUEUE_TIMEOUT_NS = 5_000_000_000L
    }
}
