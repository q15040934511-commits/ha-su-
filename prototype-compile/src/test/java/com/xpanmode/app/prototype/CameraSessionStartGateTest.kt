package com.xpanmode.app.prototype

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraSessionStartGateTest {
    @Test
    fun closeBeforeQueuedStartRejectsStart() {
        val gate = CameraSessionStartGate()

        assertTrue(gate.requestClose())
        assertFalse(gate.tryStart())
        assertTrue(gate.markClosed())
        assertFalse(gate.tryStart())
        assertTrue(gate.isClosed())
    }

    @Test
    fun startBeforeCloseCanBeClosedNormally() {
        val gate = CameraSessionStartGate()

        assertTrue(gate.tryStart())
        assertFalse(gate.tryStart())
        assertTrue(gate.requestClose())
        assertTrue(gate.isClosing())
        assertTrue(gate.markClosed())
        assertFalse(gate.markClosed())
    }

    @Test
    fun repeatedCloseDoesNotReopenOrDuplicateTheTransition() {
        val gate = CameraSessionStartGate()

        assertTrue(gate.requestClose())
        assertFalse(gate.requestClose())
        assertFalse(gate.tryStart())
        assertTrue(gate.markClosed())
        assertFalse(gate.requestClose())
    }

    @Test
    fun closeCompletionWithoutPriorStartRejectsFutureStart() {
        val gate = CameraSessionStartGate()

        assertTrue(gate.markClosed())
        assertTrue(gate.isClosing())
        assertFalse(gate.tryStart())
    }
}
