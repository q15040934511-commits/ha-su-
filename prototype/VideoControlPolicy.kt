package com.xpanmode.app.prototype

/**
 * Pure video-specific mapping for the original Hassle Kam camera control values.
 * Original flash modes: 0=OFF, 1=PHOTO AUTO/pulse, 2=continuous Torch.
 */
object VideoControlPolicy {
    const val FLASH_OFF = 0
    const val FLASH_PHOTO_AUTO = 1
    const val FLASH_TORCH = 2

    /** Photo pulse is never allowed to become a continuous video light. */
    fun shouldEnableTorch(originalFlashMode: Int, flashAvailable: Boolean): Boolean =
        flashAvailable && originalFlashMode == FLASH_TORCH
}
