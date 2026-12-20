package com.xpanmode.app.prototype

/**
 * Serial lifecycle gate for a Camera2 session.
 *
 * Call every method on the same camera Handler. A close request permanently
 * rejects later start requests, including starts that were queued after the
 * close callback had already completed.
 */
internal class CameraSessionStartGate {
    private var startRequested = false
    private var closeRequested = false
    private var closeCompleted = false

    fun tryStart(): Boolean {
        if (startRequested || closeRequested || closeCompleted) return false
        startRequested = true
        return true
    }

    /** Returns true only for the first close request. */
    fun requestClose(): Boolean {
        if (closeRequested || closeCompleted) return false
        closeRequested = true
        return true
    }

    fun isClosing(): Boolean = closeRequested || closeCompleted

    fun isClosed(): Boolean = closeCompleted

    /** Returns false when completion was already recorded. */
    fun markClosed(): Boolean {
        if (closeCompleted) return false
        closeRequested = true
        closeCompleted = true
        return true
    }
}
