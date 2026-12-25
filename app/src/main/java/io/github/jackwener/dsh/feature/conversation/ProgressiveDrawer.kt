package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.LocalReducedMotion
import io.github.jackwener.dsh.core.designsystem.Radius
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

    /** Snap to the nearest stop; a single drag from Full to 0 lands directly on Closed. */
    fun nearest(width: Dp): DrawerStop = when {
        width < rail / 2 -> DrawerStop.Closed
        width < (rail + full) / 2 -> DrawerStop.Rail
        else -> DrawerStop.Full
    }

    companion object {
        fun of(windowWidth: Dp): DrawerMetrics {
            val rail = (windowWidth * 0.18f).coerceIn(64.dp, 80.dp)
            val full = (windowWidth * 0.85f).coerceIn(240.dp, 300.dp)
                .coerceAtMost((windowWidth - 40.dp).coerceAtLeast(0.dp))
            return DrawerMetrics(rail, full)
        }
    }
}

private const val SETTLE_MS = 240
private val EDGE_GRIP = 32.dp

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
    /** Closed-state edge grip; shown on every page so the sidebar is always reachable. */
    showHandle: Boolean = true,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val metrics = remember(maxWidth) { DrawerMetrics.of(maxWidth) }
        val width = remember(metrics) { mutableFloatStateOf(metrics.width(stop).value) }
        var dragging by remember { mutableStateOf(false) }
        val c = Dsh.colors
        val reduced = LocalReducedMotion.current
        val current = width.floatValue.dp
        val overlayFraction = if (metrics.full > metrics.rail) {
            ((current.value - metrics.rail.value) / (metrics.full.value - metrics.rail.value)).coerceIn(0f, 1f)
        } else 0f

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
                stop = stop,
                width = width,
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

            // Scrim only while the full overlay expands; tap returns to Closed (README Full overlay).
            if (overlayFraction > 0f) {
                val scrimSource = remember { MutableInteractionSource() }
                val close by rememberUpdatedState(onStopChange)
                Box(
                    Modifier.fillMaxSize()
                        .background(c.scrim.copy(alpha = c.scrim.alpha * overlayFraction))
                        .clickable(interactionSource = scrimSource, indication = null, enabled = !dragging) {
                            close(DrawerStop.Closed)
                        },
                )
            }

            if (current > 0.dp) {
                Box(
                    Modifier.fillMaxHeight().width(current),
                ) {
                    // Rail uses the exact page background (README Rail: no slab, no seam); it fades
                    // out as the full sidebar fades in on top.
                    Box(
                        Modifier.requiredWidth(metrics.rail).fillMaxHeight()
                            .graphicsLayer { alpha = 1f - overlayFraction },
                    ) {
                        Box(Modifier.fillMaxSize().background(c.bgBase))
                        railContent { onStopChange(DrawerStop.Full) }
                    }
                    if (overlayFraction > 0f) {
                        Box(
                            Modifier.requiredWidth(metrics.full).fillMaxHeight()
                                .clip(Radius.xl.copy(topStart = CornerSize(0.dp), bottomStart = CornerSize(0.dp)))
                                .graphicsLayer { alpha = overlayFraction },
                        ) {
                            Box(Modifier.fillMaxSize().background(c.sidebar))
                            drawerContent { onStopChange(DrawerStop.Closed) }
                        }
                    }
                }
            }

            // Closed-state edge grip (visual only; drag is handled by the fixed full-screen layer).
            if (showHandle && stop == DrawerStop.Closed) {
                val openSidebar = stringResource(R.string.open_sidebar)
                Box(
                    Modifier.align(Alignment.CenterStart).fillMaxHeight().width(EDGE_GRIP)
                        .semantics { contentDescription = openSidebar },
                    contentAlignment = Alignment.CenterStart,
                ) {
                    Box(
                        Modifier.padding(start = 7.dp).width(3.dp).fillMaxHeight()
                            .clip(androidx.compose.foundation.shape.CircleShape)
                            .background(c.labelCaption.copy(alpha = 0.42f)),
                )
            }
            }
        }
    }
}

/**
 * One stable full-screen horizontal drag detector. It uses the Initial pointer pass so clickable
 * children receive taps normally, while any horizontal drag (including from a row) is still seen.
 * In Closed state only drags from the left edge grip open the drawer.
 */
@Composable
private fun Modifier.drawerDrag(
    metrics: DrawerMetrics,
    stop: DrawerStop,
    width: MutableFloatState,
    onStart: () -> Unit,
    onEnd: (DrawerStop) -> Unit,
): Modifier {
    val density = LocalDensity.current
    val stopNow = rememberUpdatedState(stop)
    val onStartNow = rememberUpdatedState(onStart)
    val onEndNow = rememberUpdatedState(onEnd)
    return pointerInput(metrics) {
        var enabled = false
        val edgePx = with(density) { EDGE_GRIP.toPx() }
        detectHorizontalDragGestures(
            onDragStart = { start ->
                enabled = if (stopNow.value == DrawerStop.Closed) start.x <= edgePx else true
                if (enabled) onStartNow.value()
            },
            onDragEnd = {
                if (enabled) onEndNow.value(metrics.nearest(width.floatValue.dp))
                enabled = false
            },
            onDragCancel = { enabled = false },
        ) { change, delta ->
            if (!enabled) return@detectHorizontalDragGestures
            change.consume()
            val dp = with(density) { delta.toDp().value }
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
    onSettings: () -> Unit,
) {
    val c = Dsh.colors
    Column(
        Modifier.fillMaxHeight().fillMaxWidth().background(c.bgBase)
            .statusBarsPadding().navigationBarsPadding().padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        IconBtn(R.drawable.dsw_whale, onSessions, size = 40.dp, iconSize = 26.dp,
            tint = c.labelPrimary, contentDescription = stringResource(R.string.open_sidebar))
        IconBtn(R.drawable.dsw_new_chat_outline, onNew, size = 40.dp, iconSize = 18.dp,
            contentDescription = stringResource(R.string.new_session))
        IconBtn(R.drawable.dsw_clock_outline, onAutomation, size = 40.dp, iconSize = 18.dp,
            contentDescription = stringResource(R.string.automation))
        Spacer(Modifier.weight(1f))
        IconBtn(R.drawable.dsw_sliders_two_outline, onSettings, size = 40.dp, iconSize = 18.dp,
            contentDescription = stringResource(R.string.settings))
    }
}
