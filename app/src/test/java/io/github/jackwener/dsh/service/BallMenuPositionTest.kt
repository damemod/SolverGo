package io.github.jackwener.dsh.service

import org.junit.Assert.assertEquals
import org.junit.Test

/** The readable ball menu stays inside the visible area and opens on the ball's free side. */
class BallMenuPositionTest {
    private val bounds = MiniWindowGeometry.Bounds(24, 80, 1056, 2200)

    @Test fun `menu opens to the left of a right docked ball`() {
        val (x, y) = BallMenu.position(912, 1200, 144, 144, 180, 300, bounds, 24)
        assertEquals(912 - 180 - 24, x)
        assertEquals(1200 + 72 - 150, y)
    }

    @Test fun `menu opens to the right of a left docked ball`() {
        val (x, y) = BallMenu.position(24, 1200, 144, 144, 180, 300, bounds, 24)
        assertEquals(24 + 144 + 24, x)
        assertEquals(1122, y)
    }

    @Test fun `menu clamps to top status bar and bottom navigation insets`() {
        val top = BallMenu.position(24, 80, 144, 144, 180, 300, bounds, 24)
        assertEquals(80, top.second)
        val bottom = BallMenu.position(24, 2190, 144, 144, 180, 300, bounds, 24)
        assertEquals(2200 - 300, bottom.second)
        val right = BallMenu.position(912, 1200, 144, 144, 180, 300, bounds, 24)
        assertEquals(true, right.first + 180 <= bounds.right)
    }
}
