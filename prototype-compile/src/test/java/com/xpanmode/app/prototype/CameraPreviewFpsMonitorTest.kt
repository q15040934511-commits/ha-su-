package com.xpanmode.app.prototype

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CameraPreviewFpsMonitorTest {
    @Test
    fun calculatesCadenceFromSensorTimestamps() {
        val monitor = CameraPreviewFpsMonitor(
            targetFps = 60,
            windowCapacity = 10,
            reportIntervalNs = 1L
        )
        assertNull(monitor.onSensorTimestamp(1_000_000_000L))
        assertNull(monitor.onSensorTimestamp(1_016_666_667L))

        val stats = monitor.onSensorTimestamp(1_033_333_334L)
        assertNotNull(stats)
        assertEquals(60.0, stats!!.measuredFps, 0.1)
        assertEquals(16.666667, stats.p50FrameIntervalMs, 0.01)
        assertEquals(3, stats.sampleCount)
    }

    @Test
    fun countsIntervalsThatMissTheRequestedCadence() {
        val monitor = CameraPreviewFpsMonitor(
            targetFps = 60,
            windowCapacity = 10,
            reportIntervalNs = 1L
        )
        monitor.onSensorTimestamp(1_000_000_000L)
        monitor.onSensorTimestamp(1_016_666_667L)

        val stats = monitor.onSensorTimestamp(1_050_000_001L)
        assertNotNull(stats)
        assertEquals(1, stats!!.droppedIntervals)
    }

    @Test
    fun resetsWhenSensorTimestampMovesBackwards() {
        val monitor = CameraPreviewFpsMonitor(
            targetFps = 30,
            windowCapacity = 10,
            reportIntervalNs = 1L
        )
        monitor.onSensorTimestamp(100L)
        monitor.onSensorTimestamp(110L)
        monitor.onSensorTimestamp(120L)

        assertNull(monitor.onSensorTimestamp(90L))
        assertNull(monitor.onSensorTimestamp(100L))
        val stats = monitor.onSensorTimestamp(110L)
        assertNotNull(stats)
        assertEquals(3, stats!!.sampleCount)
    }
}
