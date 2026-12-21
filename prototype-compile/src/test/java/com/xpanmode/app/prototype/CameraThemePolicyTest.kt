package com.xpanmode.app.prototype

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraThemePolicyTest {
    @Test
    fun exposesExactlyFourStableThemeKeys() {
        assertEquals(
            setOf("black_complex", "white_complex", "minimal_black", "borderless"),
            CameraThemePolicy.values().map { it.key }.toSet()
        )
    }

    @Test
    fun borderlessThemeOnlyChangesFrameDecorationPolicy() {
        val theme = CameraThemePolicy.BORDERLESS
        assertTrue(theme.borderless)
        assertTrue(theme.minimal)
        assertFalse(CameraThemePolicy.WHITE_COMPLEX.borderless)
        assertFalse(CameraThemePolicy.BLACK_COMPLEX.borderless)
        assertFalse(CameraThemePolicy.MINIMAL_BLACK.borderless)
    }

    @Test
    fun unknownSavedThemeFallsBackToWhiteComplex() {
        assertEquals(CameraThemePolicy.WHITE_COMPLEX, CameraThemePolicy.fromKey("old-or-invalid"))
        assertEquals(CameraThemePolicy.WHITE_COMPLEX, CameraThemePolicy.fromKey(null))
    }

    @Test
    fun allPrimaryAccentsAreNeutralAndNotOrange() {
        val orange = 0xFFFF8A3D.toInt()
        CameraThemePolicy.values().forEach { theme ->
            assertTrue(theme.accent != orange)
        }
    }
}
