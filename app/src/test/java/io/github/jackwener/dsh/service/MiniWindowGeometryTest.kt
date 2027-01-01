package io.github.jackwener.dsh.service

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

/**
 * v0.3 尺寸契约（B01.5）：小窗不写死 144/176/280dp，按「预览帧宽高比 + safe bounds + 形态」拟合
 * —— compact 总高 = 48dp 顶栏 + base宽/aspect（超高按可用高反算宽）；expanded 总高上限 =
 * min(480dp, 可用高×60%)、框宽 = min(base宽, (上限−48dp)×aspect)。Pixel 4（1080×2280@2.75，
 * safe≈393×757dp，9:20 帧）只作回归样例：compact 约 110×293dp、expanded 约 183×454dp。
 */
class MiniWindowGeometryTest {
    /** Pixel 4 safe bounds in px: status bar 66px on top, navigation 132px at the bottom. */
    private val pixel4 = MiniWindowGeometry.Bounds(0, 66, 1080, 2148)
    private val aspect920 = 9f / 20f

    private fun dpOf(px: Int, density: Float = 2.75f) = px / density

    private fun sizes(density: Float, bounds: MiniWindowGeometry.Bounds, aspect: Float) =
        MiniWindowGeometry.sizes(density, bounds, aspect)

    @Test fun `pixel 4 compact fits the 9x20 preview without the legacy 144dp width`() {
        val s = sizes(2.75f, pixel4, aspect920)
        assertEquals(110f, dpOf(s.compactW), 1.5f)
        assertEquals(293f, dpOf(s.compactH), 2.5f)
        // The preview area (below the 48dp bar) keeps the frame aspect: height−48 = width/aspect.
        assertEquals(110f / aspect920, dpOf(s.compactH) - 48f, 2.5f)
    }

    @Test fun `pixel 4 expanded is capped by 60 percent of the usable height`() {
        val s = sizes(2.75f, pixel4, aspect920)
        assertEquals(183f, dpOf(s.expandedW), 2f)
        assertEquals(454f, dpOf(s.expandedH), 2.5f)
        assertEquals(183f / aspect920, dpOf(s.expandedH) - 48f, 2.5f)
    }

    @Test fun `a 320dp wide phone keeps the 104dp floor and stays inside bounds`() {
        // 320×640dp safe area @2x, 9:19.5 frame.
        val bounds = MiniWindowGeometry.Bounds(0, 44, 640, 1236)
        val s = sizes(2f, bounds, 9f / 19.5f)
        assertEquals(104f, dpOf(s.compactW, 2f), 1f)
        assertEquals(48f + 104f / (9f / 19.5f), dpOf(s.compactH, 2f), 2f)
        assertTrue(s.compactW <= bounds.width && s.compactH <= bounds.height)
        assertTrue("two 48dp cells still fit", s.compactW >= 96 * 2 - 2)
        assertTrue(s.expandedW >= s.compactW && s.expandedH >= s.compactH)
    }

    @Test fun `landscape phone with a portrait frame recomputes the width from the short height`() {
        // Rotated Pixel 4: 757×345dp usable. A 9:20 frame cannot keep the 144dp base at 368dp tall.
        val bounds = MiniWindowGeometry.Bounds(0, 66, 2082, 1014)
        val s = sizes(2.75f, bounds, aspect920)
        assertTrue("never taller than the safe area", s.compactH <= bounds.height)
        assertEquals((345f - 48f) * aspect920, dpOf(s.compactW), 1.5f)
        assertEquals(345f, dpOf(s.compactH), 1f)
        assertTrue(s.expandedH <= bounds.height && s.expandedW <= bounds.width)
    }

    @Test fun `a landscape frame stays wide and short on the same phone`() {
        val bounds = MiniWindowGeometry.Bounds(0, 66, 2082, 1014)
        val s = sizes(2.75f, bounds, 20f / 9f)
        assertEquals(200f, dpOf(s.compactW), 1.5f)
        assertEquals(48f + 200f / (20f / 9f), dpOf(s.compactH), 2f)
        assertTrue(s.compactH <= bounds.height)
    }

    @Test fun `a wide tablet keeps the same fit rules without legacy branches`() {
        // 800×1200dp @2x.
        val bounds = MiniWindowGeometry.Bounds(0, 66, 1600, 2334)
        val s = sizes(2f, bounds, aspect920)
        assertEquals(144f, dpOf(s.compactW, 2f), 1.5f)
        assertEquals(48f + 144f / aspect920, dpOf(s.compactH, 2f), 2f)
        assertTrue(dpOf(s.expandedH, 2f) <= 480f + 0.5f)
        assertTrue(s.expandedW >= s.compactW && s.expandedH >= s.compactH)
    }

    @Test fun `degenerate frames and bounds never produce non positive or overflowing sizes`() {
        val s = sizes(2.75f, pixel4, 0f) // unknown frame: fall back to a square preview
        assertTrue(s.compactW > 0 && s.compactH > 0 && s.expandedW > 0 && s.expandedH > 0)
        assertTrue(s.compactH <= pixel4.height && s.expandedH <= pixel4.height)
        val tiny = sizes(2f, MiniWindowGeometry.Bounds(0, 0, 200, 200), aspect920) // split-screen sliver
        assertTrue(tiny.compactW <= 200 && tiny.compactH <= 200)
        assertTrue(tiny.compactW > 0 && tiny.compactH > 0)
        assertTrue(tiny.expandedH <= 200)
    }

    @Test fun `docked mini follows the ball to the opposite side and stays on screen`() {
        val s = sizes(2f, MiniWindowGeometry.Bounds(0, 0, 1080, 2400), aspect920)
        val (rightX, rightY) = MiniWindowGeometry.docked(
            ballX = 1080 - 120, ballY = 900, ballW = 120, ballH = 120,
            miniW = s.compactW, miniH = s.compactH, screenW = 1080, screenH = 2400, gap = 12,
        )
        assertTrue("left of the right-docked ball", rightX < 1080 - 120)
        assertEquals(900 + 60 - s.compactH / 2, rightY)
        val (leftX, _) = MiniWindowGeometry.docked(
            ballX = 0, ballY = 0, ballW = 120, ballH = 120,
            miniW = s.compactW, miniH = s.compactH, screenW = 1080, screenH = 2400, gap = 12,
        )
        assertEquals(120 + 12, leftX)
    }

    @Test fun `dragging clamps the window inside the screen on both axes`() {
        val s = sizes(2f, MiniWindowGeometry.Bounds(0, 0, 1080, 2400), aspect920)
        val (x1, y1) = MiniWindowGeometry.clamp(-80, -40, s.expandedW, s.expandedH, 1080, 2400)
        assertEquals(0, x1); assertEquals(0, y1)
        val (x2, y2) = MiniWindowGeometry.clamp(9999, 9999, s.expandedW, s.expandedH, 1080, 2400)
        assertEquals(1080 - s.expandedW, x2); assertEquals(2400 - s.expandedH, y2)
    }

    @Test fun `vertical fraction survives rotation and clamping`() {
        val s = sizes(2f, MiniWindowGeometry.Bounds(0, 0, 1080, 2400), aspect920)
        val y = 1200
        assertEquals(y, MiniWindowGeometry.yOf(MiniWindowGeometry.fraction(y, s.compactH, 2400), s.compactH, 2400))
        assertTrue(MiniWindowGeometry.yOf(MiniWindowGeometry.fraction(y, s.compactH, 2400), s.compactH, 1000) in 0..(1000 - s.compactH))
        assertEquals(0f, MiniWindowGeometry.fraction(-50, s.compactH, 500))
        // travel == 0 (the window is taller than the screen): fraction is defined as 0 and round-trips.
        assertEquals(0f, MiniWindowGeometry.fraction(500, s.compactH, 500))
    }

    // ---- Drag release: dock back beside the ball, or project + snap to the nearest fitting corner. ----

    private val bounds = MiniWindowGeometry.Bounds(0, 0, 1080, 2400)
    private val ball = intArrayOf(1080 - 120, 1000, 120, 120) // x, y, w, h: ball docked right-centre
    private val s = sizes(2f, bounds, aspect920)

    @Test fun `release near the ball re-docks beside it and keeps the dock animation`() {
        val (dx, dy) = MiniWindowGeometry.docked(ball[0], ball[1], ball[2], ball[3], s.compactW, s.compactH, bounds, 12)
        val r = MiniWindowGeometry.release(dx, dy, s.compactW, s.compactH, bounds,
            ball[0], ball[1], ball[2], ball[3], 12, vx = 0f, vy = 0f, reduceMotion = false)
        assertTrue(r.docked)
        assertEquals(dx, r.x); assertEquals(dy, r.y)
        assertTrue(r.animate)
    }

    @Test fun `release far from the ball snaps to the nearest fitting corner and stays detached`() {
        // Top-left quarter, no velocity: nearest corner is top-left.
        val r = MiniWindowGeometry.release(40, 400, s.compactW, s.compactH, bounds,
            ball[0], ball[1], ball[2], ball[3], 12, vx = 0f, vy = 0f, reduceMotion = false)
        assertFalse(r.docked)
        assertEquals(bounds.left, r.x)
        assertEquals(bounds.top, r.y)
        assertTrue(r.animate)
    }

    @Test fun `release velocity projects the corner choice before snapping`() {
        // Just left of centre but thrown hard to the right: lands on the right edge, not the left.
        val startX = bounds.width / 2 - s.compactW - 10
        val r = MiniWindowGeometry.release(startX, 1200, s.compactW, s.compactH, bounds,
            ball[0], ball[1], ball[2], ball[3], 12, vx = 6000f, vy = 0f, reduceMotion = false)
        assertFalse(r.docked)
        assertEquals(bounds.right - s.compactW, r.x)
        assertTrue(abs(r.y - (bounds.top + (bounds.height - s.compactH) / 2)) <= 1 ||
            r.y == bounds.top || r.y == bounds.bottom - s.compactH)
    }

    @Test fun `a hard throw past the edge clamps to the boundary`() {
        val r = MiniWindowGeometry.release(100, 100, s.compactW, s.compactH, bounds,
            ball[0], ball[1], ball[2], ball[3], 12, vx = 20000f, vy = 20000f, reduceMotion = false)
        assertEquals(bounds.right - s.compactW, r.x)
        assertEquals(bounds.bottom - s.compactH, r.y)
    }

    @Test fun `reduce motion keeps the same targets but drops the animation`() {
        val (dx, dy) = MiniWindowGeometry.docked(ball[0], ball[1], ball[2], ball[3], s.compactW, s.compactH, bounds, 12)
        val dock = MiniWindowGeometry.release(dx, dy, s.compactW, s.compactH, bounds,
            ball[0], ball[1], ball[2], ball[3], 12, vx = 0f, vy = 0f, reduceMotion = true)
        assertTrue(dock.docked); assertTrue(!dock.animate)
        val corner = MiniWindowGeometry.release(40, 400, s.compactW, s.compactH, bounds,
            ball[0], ball[1], ball[2], ball[3], 12, vx = 0f, vy = 0f, reduceMotion = true)
        assertFalse(corner.docked); assertEquals(bounds.top, corner.y); assertTrue(!corner.animate)
    }

    // ---- §2.2/§5.5: the bar's short status hides in full instead of ellipsizing or squeezing the cells. ----

    // Pixel 4 expanded bar: 183dp wide window; two 48dp cells + 11dp chrome leave ~76dp of leftover.
    private val barW = (183 * 2.75f).toInt() // window width in px @2.75x
    private val cell = (48 * 2.75f).toInt()
    private val chrome = (11 * 2.75f).toInt()

    @Test fun `bar status shows only when a third cell is left and the whole line fits`() {
        val short = (60 * 2.75f).toFloat() // 「工作中 · 12:34」-ish: fits ~76dp of leftover
        assertTrue(MiniWindowGeometry.barStatusVisible(barW, 2 * cell, chrome, cell, short))
        val long = (90 * 2.75f).toFloat() // wider than the leftover: hide the whole line
        assertFalse(MiniWindowGeometry.barStatusVisible(barW, 2 * cell, chrome, cell, long))
        assertTrue("no ellipsis allowed", MiniWindowGeometry.barStatusVisible(barW, 2 * cell, chrome, cell, (76 * 2.75f).toFloat()))
        assertFalse(MiniWindowGeometry.barStatusVisible(barW, 2 * cell, chrome, cell, 77 * 2.75f))
    }

    @Test fun `narrow windows and 1_3x font hide the status instead of truncating it`() {
        // Compact 110dp window: leftover ≈ 110 − 96 − 11 = 3dp < 48dp → never shown.
        val compactW = (110 * 2.75f).toInt()
        assertFalse(MiniWindowGeometry.barStatusVisible(compactW, 2 * cell, chrome, cell, 1f))
        // 144dp legacy widths from the review: leftover < 48dp → hidden despite "3 cells" heuristics.
        assertFalse(MiniWindowGeometry.barStatusVisible((144 * 2.75f).toInt(), 2 * cell, chrome, cell, 1f))
        // 1.3× system font on expanded: text scales, the rule must still hold the line whole.
        val scaled = (60 * 2.75f * 1.3f).toFloat()
        assertFalse(MiniWindowGeometry.barStatusVisible(barW, 2 * cell, chrome, cell, scaled))
    }

    @Test fun `the rule never borrows width from the two 48dp cells`() {
        // Even an empty line cannot appear when the leftover is below a third cell.
        for (w in listOf((96 * 2.75f).toInt(), (100 * 2.75f).toInt(), (120 * 2.75f).toInt(), (150 * 2.75f).toInt())) {
            assertFalse(MiniWindowGeometry.barStatusVisible(w, 2 * cell, chrome, cell, 0f))
        }
    }
}
