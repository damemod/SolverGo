package io.github.jackwener.dsh.core.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The Shizuku idle-reclaim policy: pure logic, no Android imports. Covers the clamp, the
 * enabled/holding gate and the in-flight guard that keeps a long command from having its
 * binding torn down underneath it.
 */
class ShizukuIdlePolicyTest {
    @Test fun `idle millis honors choices and clamps out of range`() {
        assertEquals(5 * 60_000L, ShizukuIdlePolicy.idleMillis(5))
        assertEquals(10 * 60_000L, ShizukuIdlePolicy.idleMillis(10))
        assertEquals(30 * 60_000L, ShizukuIdlePolicy.idleMillis(30))
        assertEquals(60 * 60_000L, ShizukuIdlePolicy.idleMillis(60))
        // clamp: a corrupted/stale preference cannot create a 0 ms busy loop or an unbounded hold
        assertEquals(60_000L, ShizukuIdlePolicy.idleMillis(0))
        assertEquals(3_600_000L, ShizukuIdlePolicy.idleMillis(999))
        assertEquals(listOf(5, 10, 30, 60), ShizukuIdlePolicy.MINUTE_CHOICES)
    }

    @Test fun `default idle window is longer than the adbd one`() {
        // A rebind can take >10 s on slow phones, so the Shizuku window must not match LocalAdb's 3 min.
        assertEquals(10, ShizukuIdlePolicy.DEFAULT_MINUTES)
        assertTrue(ShizukuIdlePolicy.DEFAULT_MINUTES >= 5)
    }

    @Test fun `reclaim needs a live binding`() {
        assertTrue(ShizukuIdlePolicy.mayReclaim(holdingBinding = true))
        // Nothing held: a stale timer must not act on a binding that is already gone.
        assertFalse(ShizukuIdlePolicy.mayReclaim(holdingBinding = false))
    }

    @Test fun `a command in flight blocks reclaim`() {
        assertTrue(ShizukuIdlePolicy.busy(1))
        assertTrue(ShizukuIdlePolicy.busy(3))
        assertFalse(ShizukuIdlePolicy.busy(0))
    }
}
