package com.xpanmode.app.prototype

import android.hardware.camera2.CaptureResult
import java.util.ArrayDeque

/**
 * Measures actual camera frame cadence from sensor timestamps.
 *
 * Call onCaptureCompleted() from CameraCaptureSession.CaptureCallback.
 * This measures frames delivered by Camera2, not display refresh or UI draw rate.
 */
class CameraPreviewFpsMonitor(
    private val targetFps: Int = 60,
    private val windowCapacity: Int = 120,
    private val reportIntervalNs: Long = 500_000_000L
) {
    data class Stats(
        val measuredFps: Double,
        val p50FrameIntervalMs: Double,
        val p95FrameIntervalMs: Double,
        val droppedIntervals: Int,
        val sampleCount: Int,
        val targetFps: Int
    )

    private val timestamps = ArrayDeque<Long>(windowCapacity)
    private var lastReportTimestampNs = 0L
    private var lastTimestampNs = 0L

    init {
        require(targetFps > 0)
        require(windowCapacity >= 3)
        require(reportIntervalNs > 0L)
    }

    @Synchronized
    fun onCaptureResult(result: CaptureResult): Stats? {
        val timestamp = result.get(CaptureResult.SENSOR_TIMESTAMP) ?: return null
        return onSensorTimestamp(timestamp)
    }

    @Synchronized
    fun onSensorTimestamp(timestampNs: Long): Stats? {
        if (timestampNs <= 0L) return null

        // A timestamp reset or backwards jump means the camera session changed.
        if (lastTimestampNs > 0L && timestampNs <= lastTimestampNs) {
            resetInternal()
        }

        timestamps.addLast(timestampNs)
        while (timestamps.size > windowCapacity) timestamps.removeFirst()
        lastTimestampNs = timestampNs

        if (timestamps.size < 3) return null
        if (lastReportTimestampNs > 0L &&
            timestampNs - lastReportTimestampNs < reportIntervalNs
        ) {
            return null
        }

        lastReportTimestampNs = timestampNs
        return calculateStats()
    }

    @Synchronized
    fun reset() = resetInternal()

    private fun resetInternal() {
        timestamps.clear()
        lastTimestampNs = 0L
        lastReportTimestampNs = 0L
    }

    private fun calculateStats(): Stats? {
        val values = timestamps.toList()
        if (values.size < 3) return null

        val intervals = values.zipWithNext { a, b -> b - a }
            .filter { it > 0L }
            .sorted()
        if (intervals.isEmpty()) return null

        val elapsed = values.last() - values.first()
        if (elapsed <= 0L) return null

        val fps = (values.size - 1) * 1_000_000_000.0 / elapsed.toDouble()
        val p50 = percentile(intervals, 0.50) / 1_000_000.0
        val p95 = percentile(intervals, 0.95) / 1_000_000.0
        val targetIntervalNs = 1_000_000_000.0 / targetFps.toDouble()
        val dropped = intervals.count { it > targetIntervalNs * 1.5 }

        return Stats(
            measuredFps = fps,
            p50FrameIntervalMs = p50,
            p95FrameIntervalMs = p95,
            droppedIntervals = dropped,
            sampleCount = intervals.size + 1,
            targetFps = targetFps
        )
    }

    private fun percentile(values: List<Long>, fraction: Double): Long {
        val index = ((values.size - 1) * fraction).toInt().coerceIn(0, values.lastIndex)
        return values[index]
    }
}
