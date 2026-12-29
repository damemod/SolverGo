package io.github.jackwener.dsh.service

import kotlin.math.max
import kotlin.math.min

/** Pure placement rules for the overlays beside the floating ball. */
internal object BallOverlayLayout {
    /** Horizontal anchor beside the ball on its free side, clamped inside [bounds]. */
    fun capsuleX(ballX: Int, ballW: Int, capsuleW: Int, gap: Int, bounds: MiniWindowGeometry.Bounds): Int {
        val onRight = ballX + ballW / 2 >= bounds.left + bounds.width / 2
        return (if (onRight) ballX - gap - capsuleW else ballX + ballW + gap)
            .coerceIn(bounds.left, (bounds.right - capsuleW).coerceAtLeast(bounds.left))
    }

    /**
     * Keeps the status capsule off the miniature window: above it when there is room, otherwise below.
     * With no miniature, the capsule stays vertically centred on the ball.
     */
    fun capsuleY(ballY: Int, ballH: Int, capsuleH: Int, miniY: Int?, miniH: Int?, gap: Int, screenH: Int): Int {
        val centered = ballY + (ballH - capsuleH) / 2
        if (miniY == null || miniH == null) return centered
        return if (miniY >= capsuleH + gap) miniY - capsuleH - gap
        else min(max(miniY + miniH + gap, 0), max(screenH - capsuleH, 0))
    }
}
