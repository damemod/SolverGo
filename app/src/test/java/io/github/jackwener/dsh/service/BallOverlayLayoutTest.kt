package io.github.jackwener.dsh.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BallOverlayLayoutTest {
    @Test
    fun capsuleStacksAboveMiniWithoutOverlap() {
        val y = BallOverlayLayout.capsuleY(ballY = 400, ballH = 56, capsuleH = 36, miniY = 300, miniH = 352, gap = 6, screenH = 900)
        assertTrue(y + 36 <= 300 - 6)
        assertEquals(258, y)
    }

    @Test
    fun capsuleFallsBelowMiniWhenNoRoomAbove() {
        val y = BallOverlayLayout.capsuleY(ballY = 40, ballH = 56, capsuleH = 36, miniY = 20, miniH = 352, gap = 6, screenH = 900)
        assertEquals(378, y)
        assertTrue(y >= 20 + 352 + 6)
    }

    @Test
    fun capsuleStaysCenteredWithoutMini() {
        assertEquals(410, BallOverlayLayout.capsuleY(400, 56, 36, null, null, 6, 900))
    }

    @Test
    fun menuStaysInsideScreenOnBothEdges() {
        val bounds = MiniWindowGeometry.Bounds(0, 0, 960, 900)
        val right = BallMenu.position(900, 400, 56, 56, 52, 220, bounds, 8)
        assertEquals(840, right.first)
        assertTrue(right.second >= 0 && right.second + 220 <= 900)
        val left = BallMenu.position(0, 400, 56, 56, 52, 220, bounds, 8)
        assertEquals(64, left.first)
    }

    @Test
    fun capsuleRespectsSafeInsetsOnBothSides() {
        val bounds = MiniWindowGeometry.Bounds(40, 30, 840, 800)
        assertEquals(704, BallOverlayLayout.capsuleX(830, 56, 120, 6, bounds))
        assertEquals(720, BallOverlayLayout.capsuleX(900, 56, 120, 6, bounds))
        assertEquals(40, BallOverlayLayout.capsuleX(-100, 56, 120, 6, bounds))
    }
}
