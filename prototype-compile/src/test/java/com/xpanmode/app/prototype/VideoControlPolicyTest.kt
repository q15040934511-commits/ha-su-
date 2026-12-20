package com.xpanmode.app.prototype

import org.junit.Assert.assertFalse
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
}
