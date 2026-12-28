package io.github.jackwener.dsh.service

import kotlin.math.max
import kotlin.math.min

/** Pure placement rules for the overlays beside the floating ball. */
internal object BallOverlayLayout {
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
