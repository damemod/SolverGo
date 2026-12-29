package io.github.jackwener.dsh.service

import kotlin.math.roundToInt

/**
 * Pure geometry for the floating background-screen window. Screen coordinates include system insets;
 * callers clamp against the full window metrics so the window never leaves the visible area.
 */
object MiniWindowGeometry {
    data class Sizes(val compactW: Int, val compactH: Int, val expandedW: Int, val expandedH: Int)
    /** Visible screen area in the same coordinate space as overlay window x/y. */
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = (right - left).coerceAtLeast(0)
        val height: Int get() = (bottom - top).coerceAtLeast(0)
    }

    fun sizes(density: Float, screenW: Int, screenH: Int, dp: (Int) -> Int): Sizes {
        return sizes(density, Bounds(0, 0, screenW, screenH), dp)
    }

    fun sizes(density: Float, bounds: Bounds, dp: (Int) -> Int): Sizes {
        val compactW = minOf(dp(144), bounds.width).coerceAtLeast(1)
        val compactH = minOf(dp(176), bounds.height).coerceAtLeast(1)
        // A 320dp screen yields 192dp at 3/5; lift the expanded floor to 200dp so the control
        // and input strips are reachable instead of being permanently hidden as "compact".
        val expandedW = minOf(dp(280), maxOf(dp(200), (bounds.width * 3f / 5f).roundToInt()))
            .coerceIn(compactW, bounds.width)
        val expandedH = minOf(dp(480), (bounds.height * 3f / 5f).roundToInt()).coerceAtLeast(compactH)
        return Sizes(compactW, compactH, expandedW, expandedH)
    }

    /** Clamps a top-left corner so the whole window stays inside the screen. */
    fun clamp(x: Int, y: Int, w: Int, h: Int, screenW: Int, screenH: Int): Pair<Int, Int> =
        clamp(x, y, w, h, Bounds(0, 0, screenW, screenH))

    fun clamp(x: Int, y: Int, w: Int, h: Int, bounds: Bounds): Pair<Int, Int> =
        x.coerceIn(bounds.left, (bounds.right - w).coerceAtLeast(bounds.left)) to
            y.coerceIn(bounds.top, (bounds.bottom - h).coerceAtLeast(bounds.top))

    /** Where the mini sits beside a docked ball: on the side with more room, vertically centered on the ball. */
    fun docked(
        ballX: Int, ballY: Int, ballW: Int, ballH: Int,
        miniW: Int, miniH: Int, screenW: Int, screenH: Int, gap: Int,
    ): Pair<Int, Int> = docked(
        ballX, ballY, ballW, ballH, miniW, miniH,
        Bounds(0, 0, screenW, screenH), gap,
    )

    fun docked(
        ballX: Int, ballY: Int, ballW: Int, ballH: Int,
        miniW: Int, miniH: Int, bounds: Bounds, gap: Int,
    ): Pair<Int, Int> {
        val onRight = ballX + ballW / 2 >= bounds.left + bounds.width / 2
        val x = if (onRight) ballX - miniW - gap else ballX + ballW + gap
        val y = ballY + ballH / 2 - miniH / 2
        return clamp(x, y, miniW, miniH, bounds)
    }

    /** Vertical position as a fraction of the available travel, so rotation preserves the user's height. */
    fun fraction(y: Int, h: Int, screenH: Int): Float {
        return fraction(y, h, Bounds(0, 0, 1, screenH))
    }

    fun fraction(y: Int, h: Int, bounds: Bounds): Float {
        val travel = (bounds.height - h).coerceAtLeast(0)
        return if (travel == 0) 0f else ((y - bounds.top).toFloat() / travel).coerceIn(0f, 1f)
    }

    fun yOf(fraction: Float, h: Int, screenH: Int): Int {
        return yOf(fraction, h, Bounds(0, 0, 1, screenH))
    }

    fun yOf(fraction: Float, h: Int, bounds: Bounds): Int {
        val travel = (bounds.height - h).coerceAtLeast(0)
        return bounds.top + (fraction.coerceIn(0f, 1f) * travel).roundToInt()
    }
}
