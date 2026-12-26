package io.github.jackwener.dsh.core.capability

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Coordinate fallback has its own quota, separate from structured screen_* actions. */
class CoordinateGateTest {
    @Test fun `enforces both min interval and sliding window`() {
        val gate = CoordinateGate()
        assertTrue(gate.admit(1_000))
        assertFalse(gate.admit(1_000 + CoordinateGate.MIN_INTERVAL_MS - 1))
        repeat(CoordinateGate.MAX_PER_WINDOW - 1) { i ->
            assertTrue(gate.admit(1_000 + (i + 1) * CoordinateGate.MIN_INTERVAL_MS))
        }
        assertFalse(gate.admit(1_000 + CoordinateGate.MAX_PER_WINDOW * CoordinateGate.MIN_INTERVAL_MS))
        // After the window passes, the oldest entries expire and the gate accepts again.
        assertTrue(gate.admit(1_000 + CoordinateGate.WINDOW_MS + CoordinateGate.MIN_INTERVAL_MS))
    }
}
