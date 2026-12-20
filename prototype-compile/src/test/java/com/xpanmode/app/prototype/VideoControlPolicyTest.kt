package com.xpanmode.app.prototype

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoControlPolicyTest {
    @Test
    fun onlyTorchModeTurnsOnVideoLight() {
        assertFalse(VideoControlPolicy.shouldEnableTorch(VideoControlPolicy.FLASH_OFF, true))
        assertFalse(VideoControlPolicy.shouldEnableTorch(VideoControlPolicy.FLASH_PHOTO_AUTO, true))
        assertTrue(VideoControlPolicy.shouldEnableTorch(VideoControlPolicy.FLASH_TORCH, true))
        assertFalse(VideoControlPolicy.shouldEnableTorch(VideoControlPolicy.FLASH_TORCH, false))
    }

    @Test
    fun variableRangeDoesNotCountAsFixed60() {
        assertFalse(VideoControlPolicy.hasExactFpsRange(listOf(30 to 60, 15 to 60), 60))
        assertTrue(VideoControlPolicy.hasExactFpsRange(listOf(30 to 60, 60 to 60), 60))
        assertTrue(VideoControlPolicy.hasExactFpsRange(listOf(30 to 30), 30))
    }

    @Test
    fun boundedThirtyRangeIsAcceptedButHigherVariableRangeIsNot() {
        assertTrue(VideoControlPolicy.hasRangeCappedAt(listOf(15 to 30), 30))
        assertFalse(VideoControlPolicy.hasRangeCappedAt(listOf(30 to 60), 30))
        assertTrue(VideoControlPolicy.hasExactFpsRange(listOf(60 to 60), 60))
    }

    @Test
    fun everySimultaneousOutputMustHaveKnownCompatibleDuration() {
        assertTrue(VideoControlPolicy.frameDurationSupports(60, 16_666_667L, 16_000_000L))
        assertFalse(VideoControlPolicy.frameDurationSupports(60, 16_666_667L, 16_666_668L))
        assertFalse(VideoControlPolicy.frameDurationSupports(60, 16_000_000L, 0L))
        assertFalse(VideoControlPolicy.frameDurationSupports(60))
    }

    @Test
    fun calculatesEncodedFpsFromFinalSamplePts() {
        assertEquals(
            60.0,
            VideoControlPolicy.effectiveFps(61L, 0L, 1_000_000L)!!,
            0.0001
        )
        assertNull(VideoControlPolicy.effectiveFps(1L, 0L, 0L))
        assertNull(VideoControlPolicy.effectiveFps(3L, 100L, 90L))
    }
}
