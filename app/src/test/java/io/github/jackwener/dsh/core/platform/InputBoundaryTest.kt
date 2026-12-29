package io.github.jackwener.dsh.core.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InputBoundaryTest {
    @Test fun focusLossEndsWaitImmediately() {
        assertEquals(0L, InputBoundary.remainingMs(10_000L, 9_000L, 9_900L, false))
    }

    @Test fun activeTypingDefersUntilSilence() {
        val t = 100_000L
        assertEquals(4_000L, InputBoundary.remainingMs(t, t, t, true))
        assertEquals(1L, InputBoundary.remainingMs(t + 3_999L, t, t, true))
        assertEquals(0L, InputBoundary.remainingMs(t + 4_000L, t, t, true))
        // A fresh keystroke restarts the silence window.
        assertEquals(4_000L, InputBoundary.remainingMs(t + 4_000L, t, t + 4_000L, true))
    }

    @Test fun hardCapPreventsIndefiniteDefer() {
        val t = 100_000L
        val last = t + InputBoundary.MAX_DEFER_MS - 1L
        assertEquals(1L, InputBoundary.remainingMs(last, t, last, true))
        assertEquals(0L, InputBoundary.remainingMs(t + InputBoundary.MAX_DEFER_MS, t, t + InputBoundary.MAX_DEFER_MS, true))
        assertTrue(InputBoundary.MAX_DEFER_MS > InputBoundary.IDLE_MS)
    }

    @Test fun unsentDraftKeepsBoundaryUntilSendOrCap() {
        val t = 100_000L
        // Focus lost but draft still present: no silence shortcut, still bounded by the cap.
        assertEquals(InputBoundary.MAX_DEFER_MS, InputBoundary.remainingMs(t, t, t, false, true))
        assertEquals(1L, InputBoundary.remainingMs(t + InputBoundary.MAX_DEFER_MS - 1L, t, t, false, true))
        assertEquals(0L, InputBoundary.remainingMs(t + InputBoundary.MAX_DEFER_MS, t, t, false, true))
        // Sending clears the draft: card publishes immediately.
        assertEquals(0L, InputBoundary.remainingMs(t, t, t, false, false))
    }
}
