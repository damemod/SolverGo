package io.github.jackwener.dsh.service

import kotlin.math.roundToInt

/**
 * Pure geometry for the floating background-screen window. Screen coordinates include system insets;
 * callers clamp against the full window metrics so the window never leaves the visible area.
 */
object MiniWindowGeometry {
    data class Sizes(val compactW: Int, val compactH: Int, val expandedW: Int, val expandedH: Int)

    fun sizes(density: Float, screenW: Int, screenH: Int, dp: (Int) -> Int): Sizes {
        val compactW = dp(96)
        val compactH = dp(176)
        val expandedW = minOf(dp(280), (screenW * 3f / 5f).roundToInt()).coerceAtLeast(compactW)
        val expandedH = minOf(dp(480), (screenH * 3f / 5f).roundToInt()).coerceAtLeast(compactH)
        return Sizes(compactW, compactH, expandedW, expandedH)
    }

    /** Clamps a top-left corner so the whole window stays inside the screen. */
    fun clamp(x: Int, y: Int, w: Int, h: Int, screenW: Int, screenH: Int): Pair<Int, Int> =
        x.coerceIn(0, (screenW - w).coerceAtLeast(0)) to y.coerceIn(0, (screenH - h).coerceAtLeast(0))

    /** Where the mini sits beside a docked ball: on the side with more room, vertically centered on the ball. */
    fun docked(
        ballX: Int, ballY: Int, ballW: Int, ballH: Int,
        miniW: Int, miniH: Int, screenW: Int, screenH: Int, gap: Int,
    ): Pair<Int, Int> {
        val onRight = ballX + ballW / 2 >= screenW / 2
        val x = if (onRight) ballX - miniW - gap else ballX + ballW + gap
        val y = ballY + ballH / 2 - miniH / 2
        return clamp(x, y, miniW, miniH, screenW, screenH)
    }

    /** Vertical position as a fraction of the available travel, so rotation preserves the user's height. */
    fun fraction(y: Int, h: Int, screenH: Int): Float {
        val travel = (screenH - h).coerceAtLeast(0)
        return if (travel == 0) 0f else (y.toFloat() / travel).coerceIn(0f, 1f)
    }

    fun yOf(fraction: Float, h: Int, screenH: Int): Int {
        val travel = (screenH - h).coerceAtLeast(0)
        return (fraction.coerceIn(0f, 1f) * travel).roundToInt()
    }
}
