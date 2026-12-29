package io.github.jackwener.dsh.core.designsystem

import androidx.compose.ui.unit.dp

/** Shared spacing scale for Compose and for native views mirrored through resources. */
object DshSpace {
    val half = 4.dp
    val x1 = 8.dp
    val x1_5 = 12.dp
    val x2 = 16.dp
    val x2_5 = 20.dp
    val x3 = 24.dp
    val x4 = 32.dp
}

/** Signal and component sizes. Visual size and hit target are intentionally separate. */
object DshSize {
    val Touch = 48.dp
    val Icon = 40.dp
    val ButtonSm = 36.dp
    val ButtonMd = 42.dp
    val ButtonLg = 48.dp
    val InputMin = 52.dp
    val TopBar = 56.dp
    val MiniHeader = 48.dp
    val MiniCompactW = 144.dp
    val MiniCompactH = 176.dp
    val MiniExpandedW = 280.dp
    val MiniExpandedH = 480.dp
    val SwitchTrackW = 50.dp
    val SwitchTrackH = 32.dp
    val SwitchThumb = 24.dp
}

/** Motion durations stay small and predictable; reduced-motion callers snap to the final state. */
object DshMotion {
    const val instant = 0
    const val micro = 90
    const val enter = 160
    const val exit = 140
    const val standard = 200
    const val emphasized = 280
    /** Bounded loop periods for the spinner/text shimmer and the resting whale bob. */
    const val loop = 1500
    const val bob = 800
}
