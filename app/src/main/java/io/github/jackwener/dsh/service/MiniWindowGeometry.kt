package io.github.jackwener.dsh.service

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Pure geometry for the floating background-screen window. Screen coordinates include system insets;
 * callers clamp against the full window metrics so the window never leaves the visible area.
 */
object MiniWindowGeometry {
    data class Sizes(val compactW: Int, val compactH: Int, val expandedW: Int, val expandedH: Int)
    /** One drag-release outcome: re-dock beside the ball, or the corner-snap target (and whether to animate it). */
    data class Release(val docked: Boolean, val x: Int, val y: Int, val animate: Boolean)
    /** Visible screen area in the same coordinate space as overlay window x/y. */
    data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = (right - left).coerceAtLeast(0)
        val height: Int get() = (bottom - top).coerceAtLeast(0)
    }

    /** Fixed top bar: exactly two 48dp touch cells (expand + close); the minimum window width is those two cells. */
    const val BAR_DP = 48
    const val MIN_W_DP = 96
    /** Release within 2.5 ball widths of the ball's centre counts as "aiming at the ball" → re-dock. */
    private const val DOCK_RADIUS_FACTOR = 2.5f
    /** Velocity projection horizon in seconds for choosing the snap corner (a short, predictable glide). */
    private const val PROJECT_S = 0.25f

    /**
     * Fits both window forms from the preview frame's aspect and the safe bounds (B01.5 v0.3 §2.2).
     * Math runs in dp; results are px. compact: base width from the usable width (portrait frames
     * clamp to 104–144dp, landscape/square cap at 200dp), total height = bar + base/aspect, and when
     * that exceeds the usable height the width is recomputed from it. expanded: total height is
     * capped at min(480dp, usable height × 60%), frame width = min(base, (cap − bar) × aspect).
     * No legacy 144/176/280dp constants and no wide-branch thresholds: every device derives the same way.
     */
    fun sizes(density: Float, bounds: Bounds, frameAspect: Float): Sizes {
        val aspect = if (frameAspect > 0f) frameAspect else 1f
        val wDp = bounds.width / density
        val hDp = bounds.height / density
        val minW = minOf(MIN_W_DP.toFloat(), wDp)
        fun fit(baseW: Float): Pair<Float, Float> {
            var w = baseW.coerceAtMost(wDp).coerceAtLeast(minW)
            var h = BAR_DP + w / aspect
            if (h > hDp) { // taller than the usable area: derive the width back from the available height
                h = hDp
                w = ((h - BAR_DP) * aspect).coerceAtLeast(1f)
            }
            return w to h
        }
        val compactBase = if (aspect < 1f) (wDp * 0.28f).coerceIn(104f, 144f) else minOf(wDp * 0.40f, 200f)
        val expandedBase = if (aspect < 1f) (wDp * 0.60f).coerceIn(160f, 240f) else minOf(wDp * 0.62f, 300f)
        val cap = minOf(480f, hDp * 0.60f)
        val (cw, ch) = fit(compactBase)
        val (ew, eh) = fit(minOf(expandedBase, (cap - BAR_DP) * aspect))
        fun px(v: Float) = (v * density).roundToInt().coerceAtLeast(1)
        return Sizes(px(cw), px(ch), maxOf(px(ew), px(cw)), maxOf(px(eh), px(ch)))
    }

    /**
     * Drag release: within 2.5 ball widths of the ball's centre → re-dock beside it ([docked]);
     * otherwise project the release point by its velocity for [PROJECT_S] and snap to the nearest
     * corner whose full window fits, clamped to [bounds] — no long rubber-band back. With
     * [reduceMotion] the target is identical but the caller jumps straight to it.
     */
    fun release(
        x: Int, y: Int, w: Int, h: Int, bounds: Bounds,
        ballX: Int, ballY: Int, ballW: Int, ballH: Int, gap: Int,
        vx: Float, vy: Float, reduceMotion: Boolean,
    ): Release {
        val cx = x + w / 2f; val cy = y + h / 2f
        val dockRadius = DOCK_RADIUS_FACTOR * maxOf(ballW, ballH)
        if (ballW > 0 && hypot(cx - (ballX + ballW / 2f), cy - (ballY + ballH / 2f)) <= dockRadius) {
            val (dx, dy) = docked(ballX, ballY, ballW, ballH, w, h, bounds, gap)
            return Release(docked = true, x = dx, y = dy, animate = !reduceMotion)
        }
        val px = cx + vx * PROJECT_S
        val py = cy + vy * PROJECT_S
        val leftX = bounds.left.toFloat(); val rightX = (bounds.right - w).toFloat()
        val topY = bounds.top.toFloat(); val bottomY = (bounds.bottom - h).toFloat()
        val sx = if (abs(px - (leftX + w / 2f)) <= abs(px - (rightX + w / 2f))) leftX else rightX
        val sy = if (abs(py - (topY + h / 2f)) <= abs(py - (bottomY + h / 2f))) topY else bottomY
        return Release(docked = false, x = sx.roundToInt(), y = sy.roundToInt(), animate = !reduceMotion)
    }

    /**
     * §2.2/§5.5: the bar's one-line status is shown only when the space left of the two 48dp cells
     * is at least a third cell AND the whole measured line fits it — otherwise it hides in full:
     * never ellipsized, never squeezing the buttons, honest under 1.3× system font too (the caller
     * measures the scaled text). [chromePx] covers the bar's padding and the text's margin.
     */
    fun barStatusVisible(barWidthPx: Int, buttonsPx: Int, chromePx: Int, minCellPx: Int, textWidthPx: Float): Boolean {
        val leftover = barWidthPx - buttonsPx - chromePx
        return leftover >= minCellPx && textWidthPx <= leftover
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
