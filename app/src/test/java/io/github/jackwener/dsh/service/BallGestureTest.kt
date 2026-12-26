package io.github.jackwener.dsh.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Floating-ball gesture semantics: deliberate stop, safe cancel, and edge fling. */
class BallGestureTest {
    @Test fun `tap stays a tap while running`() {
        val g = BallGesture()
        g.down(0L, canStop = true)
        assertFalse(g.tick(299L))
        assertEquals(BallGesture.Release.Tap, g.up(299L, canStop = true))
    }

    @Test fun `holding while running fires once and rings`() {
        val g = BallGesture()
        g.down(0L, canStop = true)
        assertFalse(g.tick(300L))
        assertEquals(0f, g.progress(300L), 0.001f)
        assertFalse(g.tick(650L))
        assertEquals(0.5f, g.progress(650L), 0.001f)
        assertTrue(g.tick(1000L))
        assertEquals(1f, g.progress(1000L), 0.001f)
        assertEquals(BallGesture.Release.Stopped, g.up(1100L, canStop = true))
    }

    @Test fun `releasing during the fill cancels without opening`() {
        val g = BallGesture()
        g.down(0L, canStop = true)
        g.tick(400L)
        assertEquals(BallGesture.Release.Cancelled, g.up(500L, canStop = true))
        assertNull(g.nextAt())
    }

    @Test fun `moving past slop is always a drag, never a stop or tap`() {
        val g = BallGesture()
        g.down(0L, canStop = true)
        g.tick(400L)
        g.moved()
        assertFalse(g.tick(2000L))
        assertEquals(BallGesture.Release.Drag, g.up(2000L, canStop = true))
    }

    @Test fun `idle long hold opens voice while idle tap opens panel`() {
        val short = BallGesture()
        short.down(0L, canStop = false)
        assertEquals(BallGesture.Release.Tap, short.up(200L, canStop = false))
        val long = BallGesture()
        long.down(0L, canStop = false)
        assertEquals(BallGesture.Release.Voice, long.up(600L, canStop = false))
    }

    @Test fun `fling to opposite edge wins over nearest edge`() {
        assertFalse(BallGesture.flingSide(900, 48, 1000, -1200f)!!)
        assertTrue(BallGesture.flingSide(52, 48, 1000, 1200f)!!)
        assertNull(BallGesture.flingSide(900, 48, 1000, 100f))
    }
}
