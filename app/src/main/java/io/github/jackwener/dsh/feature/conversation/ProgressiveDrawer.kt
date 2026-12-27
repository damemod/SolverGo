package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.LocalReducedMotion
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.pressable
import kotlin.math.min
import kotlin.math.roundToInt

/** Three progressive stops (README drawer.webp): Closed → Rail → Full. */
enum class DrawerStop { Closed, Rail, Full }

/**
 * Widths derived from the real window (no hardcoded phone width): rail ≈ 18% (64–80 dp),
 * full ≤ 300 dp and always leaves the conversation reachable. Full is an overlay with scrim.
 */
data class DrawerMetrics(val rail: Dp, val full: Dp) {
    fun width(stop: DrawerStop): Dp = when (stop) {
        DrawerStop.Closed -> 0.dp
        DrawerStop.Rail -> rail
        DrawerStop.Full -> full
    }

    /** 0→1 reflows the page; beyond 1 (overlay) the page stays translated by the rail. */
    fun contentOffset(current: Dp): Dp = if (current <= rail) current else rail

    /**
     * Asymmetric hysteresis: one gesture collapses Full→Closed or opens Closed→Full; Rail is only
     * chosen when the drag actually stops near the rail. A drag is itself a free-slide preview:
     * releasing in the origin's band returns to the origin without jumping to another stop.
     */
    fun snap(width: Dp, velocityDpPerSec: Float = 0f, from: DrawerStop = DrawerStop.Closed): DrawerStop {
        if (velocityDpPerSec < -FLICK_DP_S) return DrawerStop.Closed
        if (velocityDpPerSec > FLICK_DP_S) return DrawerStop.Full
        val w = width.value
        val r = rail.value
        return when (from) {
            DrawerStop.Closed -> when {
                w < r * 0.5f -> DrawerStop.Closed
                w < r + COMMIT_DP.value -> DrawerStop.Rail
                else -> DrawerStop.Full
            }
            DrawerStop.Rail -> when {
                w < r * 0.5f -> DrawerStop.Closed
                w > r + COMMIT_DP.value -> DrawerStop.Full
                else -> DrawerStop.Rail
            }
            DrawerStop.Full -> when {
                // Collapsing is one gesture: a leftward drag past the rail band closes outright
                // instead of parking at the rail (a quick leftward flick closes above too).
                w < r + COMMIT_DP.value -> DrawerStop.Closed
                else -> DrawerStop.Full
            }
        }
    }

    companion object {
        const val FLICK_DP_S = 180f
        val COMMIT_DP = 24.dp
        fun of(windowWidth: Dp): DrawerMetrics {
            val rail = (windowWidth * 0.18f).coerceIn(64.dp, 80.dp)
            val full = (windowWidth * 0.85f).coerceIn(240.dp, 300.dp)
                .coerceAtMost((windowWidth - 40.dp).coerceAtLeast(0.dp))
            return DrawerMetrics(rail, full)
        }
    }
}

private const val SETTLE_MS = 240

private fun overlayFractionOf(widthPx: Float, railPx: Float, fullPx: Float) =
    if (fullPx > railPx) ((widthPx - railPx) / (fullPx - railPx)).coerceIn(0f, 1f) else 0f

/**
 * Gesture-first three-stop drawer (README drawer.webp):
 * - one fixed full-screen gesture layer owns horizontal drags through the Initial pointer pass, so
 *   sidebar rows keep receiving normal taps/clicks and the drag surface never shrinks mid-gesture;
 * - 0→1 reflows the conversation within the remaining width; 1→2 is an overlay with scrim;
 * - release snaps to the nearest stop with a short non-bouncy tween (reduced-motion snaps).
 */
@Composable
fun ProgressiveDrawer(
    stop: DrawerStop,
    onStopChange: (DrawerStop) -> Unit,
    drawerContent: @Composable (onClose: () -> Unit) -> Unit,
    railContent: @Composable (onOpen: () -> Unit) -> Unit,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val metrics = remember(maxWidth) { DrawerMetrics.of(maxWidth) }
        val width = remember(metrics) { mutableFloatStateOf(metrics.width(stop).value) }
        var dragging by remember { mutableStateOf(false) }
        val c = Dsh.colors
        val reduced = LocalReducedMotion.current
        // The overlay layer is only composed once the drawer actually passes the rail. At the rail
        // stop the full sidebar (alpha 0) used to stay in the tree and intercept every tap.
        val hasOverlay by remember(metrics, width) {
            derivedStateOf { width.floatValue > metrics.rail.value + 0.01f }
        }

        LaunchedEffect(stop, dragging, metrics, reduced) {
            if (!dragging) {
                val target = metrics.width(stop).value
                if (width.floatValue != target) {
                    if (reduced) width.floatValue = target
                    else animate(width.floatValue, target, animationSpec = tween<Float>(SETTLE_MS, easing = FastOutSlowInEasing)) { value, _ ->
                        width.floatValue = value
                    }
                }
            }
        }

        Box(
            Modifier.fillMaxSize().drawerDrag(
                metrics = metrics,
                width = width,
                from = stop,
                onStart = { dragging = true },
                onEnd = { next -> dragging = false; onStopChange(next) },
            ),
        ) {
            // 0→1: the page reflows into the remaining width (never pushed off-screen); 1→2: overlay on top.
            Box(
                Modifier.fillMaxSize().layout { measurable, constraints ->
                    val inset = min(width.floatValue, metrics.rail.value).dp.roundToPx()
                    val inner = constraints.copy(minWidth = 0, maxWidth = (constraints.maxWidth - inset).coerceAtLeast(0))
                    val placeable = measurable.measure(inner)
                    layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(inset, 0) }
                },
            ) { content() }

            // Composition is driven only by stable state (dragging / stop); every per-frame width
            // read happens inside layout/graphicsLayer lambdas so dragging never recomposes content.
            if (dragging || stop != DrawerStop.Closed) {
                // 0→1: compact rail grows from the left edge and fades as the full overlay covers it.
                if (!hasOverlay) {
                    Box(
                        Modifier.fillMaxHeight().layout { measurable, constraints ->
                            val railPx = metrics.rail.value.dp.roundToPx()
                            val w = min(width.floatValue, metrics.rail.value).dp.roundToPx().coerceIn(0, railPx)
                            val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = railPx))
                            layout(w, constraints.maxHeight) { placeable.place(0, 0) }
                        }.clipToBounds(),
                    ) {
                        Box(
                            Modifier.requiredWidth(metrics.rail).fillMaxHeight()
                                .graphicsLayer { alpha = 1f - overlayFractionOf(width.floatValue, metrics.rail.value, metrics.full.value) },
                        ) {
                            Box(Modifier.fillMaxSize().background(c.bgBase))
                            railContent { onStopChange(DrawerStop.Full) }
                        }
                    }
                }
                if (hasOverlay) {
                    val scrimSource = remember { MutableInteractionSource() }
                    val close by rememberUpdatedState(onStopChange)
                    Box(
                        Modifier.fillMaxSize()
                            .graphicsLayer { alpha = overlayFractionOf(width.floatValue, metrics.rail.value, metrics.full.value) }
                            .background(c.scrim)
                            .clickable(interactionSource = scrimSource, indication = null, enabled = stop == DrawerStop.Full && !dragging) {
                                close(DrawerStop.Closed)
                            },
                    )
                    Box(
                        Modifier.fillMaxHeight().layout { measurable, constraints ->
                            val fullPx = metrics.full.value.dp.roundToPx()
                            val w = width.floatValue.dp.roundToPx().coerceIn(0, fullPx)
                            val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = fullPx))
                            layout(w, constraints.maxHeight) { placeable.place(0, 0) }
                        }.clipToBounds(),
                    ) {
                        Box(
                            Modifier.requiredWidth(metrics.full).fillMaxHeight()
                                .clip(Radius.xl.copy(topStart = CornerSize(0.dp), bottomStart = CornerSize(0.dp)))
                                .graphicsLayer { alpha = overlayFractionOf(width.floatValue, metrics.rail.value, metrics.full.value) },
                        ) {
                            Box(Modifier.fillMaxSize().background(c.sidebar))
                            drawerContent { onStopChange(DrawerStop.Closed) }
                        }
                    }
                }
            }
        }
    }
}

/**
 * One stable full-screen horizontal drag detector. It uses the Initial pointer pass so clickable
 * children receive taps normally, while any horizontal drag from anywhere on the screen pulls the
 * drawer; vertical gestures are claimed by the O rail / lists before their own axis slop.
 */
@Composable
private fun Modifier.drawerDrag(
    metrics: DrawerMetrics,
    width: MutableFloatState,
    from: DrawerStop,
    onStart: () -> Unit,
    onEnd: (DrawerStop) -> Unit,
): Modifier {
    val density = LocalDensity.current
    val onStartNow = rememberUpdatedState(onStart)
    val onEndNow = rememberUpdatedState(onEnd)
    return pointerInput(metrics, from) {
        var lastAt = 0L
        var velocity = 0f
        detectHorizontalDragGestures(
            onDragStart = { _ ->
                lastAt = 0L
                velocity = 0f
                onStartNow.value()
            },
            onDragEnd = {
                if (System.currentTimeMillis() - lastAt > 80L) velocity = 0f
                onEndNow.value(metrics.snap(width.floatValue.dp, velocity, from))
            },
            onDragCancel = { onEndNow.value(metrics.snap(width.floatValue.dp, 0f, from)) },
        ) { change, delta ->
            change.consume()
            val dp = with(density) { delta.toDp().value }
            val dt = change.uptimeMillis - lastAt
            if (lastAt > 0L && dt in 4L..100L) {
                velocity = velocity * 0.6f + (dp / dt) * 1000f * 0.4f
            }
            lastAt = change.uptimeMillis
            width.floatValue = (width.floatValue + dp).coerceIn(0f, metrics.full.value)
        }
    }
}

/** Compact icon rail: the app's own icons and colors (README Rail), no capsule backgrounds. */
@Composable
fun DrawerRail(
    onNew: () -> Unit,
    onSessions: () -> Unit,
    onAutomation: () -> Unit,
    onOverview: () -> Unit = {},
    onEngine: () -> Unit = {},
    onSettings: () -> Unit,
) {
    val c = Dsh.colors
    val circle = CircleShape
    val borderedTile = Modifier.size(40.dp).clip(circle)
        .background(c.bgBase).border(io.github.jackwener.dsh.core.designsystem.Hairline, c.borderL1, circle)
    val filledTile = Modifier.size(40.dp).clip(circle).background(c.hoverSolid)

    Column(
        Modifier.fillMaxHeight().fillMaxWidth().background(c.bgBase)
            .statusBarsPadding().navigationBarsPadding().padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconBtn(R.drawable.dsw_whale, onSessions, size = 40.dp, iconSize = 26.dp,
            tint = c.labelPrimary, contentDescription = stringResource(R.string.open_sidebar))
        Box(filledTile.pressable(onNew, circle), contentAlignment = Alignment.Center) {
            DIcon(R.drawable.dsw_new_chat_outline, size = 18.dp, tint = c.labelPrimary,
                contentDescription = stringResource(R.string.new_session))
        }
        Box(borderedTile.pressable(onAutomation, circle), contentAlignment = Alignment.Center) {
            DIcon(R.drawable.dsw_clock_outline, size = 18.dp, tint = c.labelSecondary,
                contentDescription = stringResource(R.string.automation))
        }
        Box(borderedTile.pressable(onOverview, circle), contentAlignment = Alignment.Center) {
            DIcon(R.drawable.dsw_folder_open_outline, size = 18.dp, tint = c.labelSecondary,
                contentDescription = stringResource(R.string.overview_title))
        }
        Box(borderedTile.pressable(onEngine, circle), contentAlignment = Alignment.Center) {
            DIcon(R.drawable.dsw_gauge_outline, size = 18.dp, tint = c.labelSecondary,
                contentDescription = stringResource(R.string.engine))
        }
        Spacer(Modifier.weight(1f))
        Box(borderedTile.pressable(onSettings, circle), contentAlignment = Alignment.Center) {
            DIcon(R.drawable.dsw_sliders_two_outline, size = 18.dp, tint = c.labelSecondary,
                contentDescription = stringResource(R.string.settings))
        }
    }
}
