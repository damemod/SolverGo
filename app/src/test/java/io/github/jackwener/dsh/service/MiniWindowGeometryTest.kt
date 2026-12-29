package io.github.jackwener.dsh.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards the floating background-screen window's docking, dragging and rotation invariants. */
class MiniWindowGeometryTest {
    private val sizes = MiniWindowGeometry.sizes(2f, 1080, 2400) { it * 2 }

    @Test fun `docked mini follows the ball to the opposite side and stays on screen`() {
        val (rightX, rightY) = MiniWindowGeometry.docked(
            ballX = 1080 - 120, ballY = 900, ballW = 120, ballH = 120,
            miniW = sizes.compactW, miniH = sizes.compactH, screenW = 1080, screenH = 2400, gap = 12,
        )
        assertTrue("left of the right-docked ball", rightX < 1080 - 120)
        assertEquals(900 + 60 - sizes.compactH / 2, rightY)

        val (leftX, _) = MiniWindowGeometry.docked(
            ballX = 0, ballY = 0, ballW = 120, ballH = 120,
            miniW = sizes.compactW, miniH = sizes.compactH, screenW = 1080, screenH = 2400, gap = 12,
        )
        assertEquals(120 + 12, leftX)
    }

    @Test fun `dragging clamps the window inside the screen on both axes`() {
        val (x1, y1) = MiniWindowGeometry.clamp(-80, -40, sizes.expandedW, sizes.expandedH, 1080, 2400)
        assertEquals(0, x1)
        assertEquals(0, y1)
        val (x2, y2) = MiniWindowGeometry.clamp(9999, 9999, sizes.expandedW, sizes.expandedH, 1080, 2400)
        assertEquals(1080 - sizes.expandedW, x2)
        assertEquals(2400 - sizes.expandedH, y2)
    }

    @Test fun `expanded size is bounded by the screen and never smaller than compact`() {
        assertEquals(288, sizes.compactW)
        assertEquals(352, sizes.compactH)
        assertTrue(sizes.expandedW >= sizes.compactW)
        assertTrue(sizes.expandedH >= sizes.compactH)
        assertTrue(sizes.expandedW <= 1080 * 3f / 5f + 1)
        assertTrue(sizes.expandedH <= 2400 * 3f / 5f + 1)
        val small = MiniWindowGeometry.sizes(1f, 320, 480) { it }
        assertTrue(small.expandedW <= 320)
        assertTrue(small.expandedH <= 480)
    }

    @Test fun `vertical fraction survives rotation and clamping`() {
        val y = 1200
        val f = MiniWindowGeometry.fraction(y, sizes.compactH, 2400)
        assertEquals(y, MiniWindowGeometry.yOf(f, sizes.compactH, 2400))
        val rotatedY = MiniWindowGeometry.yOf(f, sizes.compactH, 1000)
        assertTrue(rotatedY in 0..(1000 - sizes.compactH))
        assertEquals(0f, MiniWindowGeometry.fraction(-50, sizes.compactH, 500))
        assertEquals(1f, MiniWindowGeometry.fraction(500, sizes.compactH, 500))
    }

    @Test fun `safe bounds keep the mini inside cutout and navigation insets`() {
        val bounds = MiniWindowGeometry.Bounds(0, 80, 1080, 2320)
        val (x, y) = MiniWindowGeometry.clamp(9999, 9999, sizes.expandedW, sizes.expandedH, bounds)
        assertEquals(1080 - sizes.expandedW, x)
        assertEquals(2320 - sizes.expandedH, y)
        val (x0, y0) = MiniWindowGeometry.clamp(-50, -50, sizes.compactW, sizes.compactH, bounds)
        assertEquals(0, x0)
        assertEquals(80, y0)
        val f = MiniWindowGeometry.fraction(1000, sizes.compactH, bounds)
        assertEquals(1000, MiniWindowGeometry.yOf(f, sizes.compactH, bounds))
    }
}
