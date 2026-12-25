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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import io.github.jackwener.dsh.core.designsystem.Whale
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Three progressive stops:
 * 0 Closed — conversation fills the screen;
 * 1 Rail — a compact icon rail translates the conversation right;
 * 2 Full — the complete sidebar slides OVER the conversation (scrim + overlay, no extra squeeze).
 */
enum class DrawerStop { Closed, Rail, Full }

/**
 * Drawer widths derived from the real window instead of one hardcoded phone size: the rail takes
 * roughly a fifth of the width (bounded for touch targets), and the full sidebar stays at most
 * 300 dp (a little less on very small phones). Full is an overlay, so it never squeezes the page.
 */
data class DrawerMetrics(val rail: Dp, val full: Dp) {
    fun width(stop: DrawerStop): Dp = when (stop) {
        DrawerStop.Closed -> 0.dp
        DrawerStop.Rail -> rail
        DrawerStop.Full -> full
    }

    /** 0→1 translates the page with the drawer; beyond 1 (overlay) the page stays translated by the rail. */
    fun contentOffset(current: Dp): Dp = if (current <= rail) current else rail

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
/** Touchable width of the closed-state grip; the visible dots stay narrow near its left edge. */
private val HANDLE_WIDTH = 32.dp

/**
 * Three-stop progressive sidebar with gesture-first interaction:
 * - the slim edge grip (shown only while closed) is drag-only: pull right to reveal the rail, keep pulling
 *   to expand into the full overlay; it never acts as a click-to-open button;
 * - 0→1 translation moves the page with the drawer, 1→2 expansion is an overlay with a fading scrim, so the
 *   full sidebar never squeezes or pushes the conversation out of view;
 * - drags follow the finger synchronously (no coroutine per frame); release settles to the nearest stop with a
 *   short non-bouncy tween. Reduced-motion snaps immediately.
 */
@Composable
fun ProgressiveDrawer(
    stop: DrawerStop,
    onStopChange: (DrawerStop) -> Unit,
    drawerContent: @Composable (onClose: () -> Unit) -> Unit,
    railContent: @Composable (onOpen: () -> Unit) -> Unit,
    /** Show the closed-state edge grip only on pages where the sidebar is not opened by another affordance. */
    showHandle: Boolean = true,
    content: @Composable () -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val metrics = remember(maxWidth) { DrawerMetrics.of(maxWidth) }
        val width = remember(metrics) { mutableFloatStateOf(metrics.width(stop).value) }
        var dragging by remember { mutableStateOf(false) }
        val c = Dsh.colors
        val density = LocalDensity.current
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

        // 0→1: the page stays in place and adapts its width to the rail; it is never translated out of
        // the viewport (no blind strip on the trailing edge). 1→2 is the full overlay on top.
        Box(
            Modifier.fillMaxSize().layout { measurable, constraints ->
                // Quantise to whole dp: reflow is still per-frame smooth but children re-measure at most
                // ~80 times across the animation instead of once per sub-pixel pointer event.
                val inset = min(width.floatValue, metrics.rail.value).dp.roundToPx()
                val inner = constraints.copy(maxWidth = (constraints.maxWidth - inset).coerceAtLeast(0))
                val placeable = measurable.measure(inner)
                layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(inset, 0) }
            }.then(
                if (stop == DrawerStop.Closed && !dragging) Modifier else Modifier.drawerDrag(
                    metrics, width, { dragging = true }, { dragging = false; onStopChange(it) },
                ),
            ),
        ) { content() }

        // Scrim appears only while the full overlay expands; tapping it returns to the compact rail.
        if (overlayFraction > 0f) {
            val scrimSource = remember { MutableInteractionSource() }
            val closeToRail by rememberUpdatedState(onStopChange)
            Box(
                Modifier.fillMaxSize()
                    .background(c.scrim.copy(alpha = c.scrim.alpha * overlayFraction))
                    .drawerDrag(metrics, width, { dragging = true }, { dragging = false; onStopChange(it) })
                    .clickable(interactionSource = scrimSource, indication = null, enabled = !dragging) {
                        closeToRail(DrawerStop.Closed)
                    },
            )
        }

        if (current > 0.dp) {
            Box(
                Modifier.fillMaxHeight().width(current)
                    .clip(io.github.jackwener.dsh.core.designsystem.Radius.xl.copy(topStart = androidx.compose.foundation.shape.CornerSize(0.dp), bottomStart = androidx.compose.foundation.shape.CornerSize(0.dp))),
            ) {
                // Rail blends into the page (page background, no full-height sidebar slab); the full
                // sidebar fades in on top as the rail fades out, so crossing the stop never jumps.
                Box(
                    Modifier.requiredWidth(metrics.rail).fillMaxHeight()
                        .graphicsLayer { alpha = 1f - overlayFraction * 0.65f },
                ) {
                    Box(Modifier.fillMaxSize().background(c.bgBase.copy(alpha = 0.90f)))
                    railContent { onStopChange(DrawerStop.Full) }
                }
                if (overlayFraction > 0f) {
                    Box(
                        Modifier.requiredWidth(metrics.full).fillMaxHeight()
                            .graphicsLayer { alpha = overlayFraction },
                    ) {
                        Box(Modifier.fillMaxSize().background(c.sidebar))
                        drawerContent { onStopChange(DrawerStop.Closed) }
                    }
                }
                // Drag anywhere on the open drawer: pull right to expand, left to close.
                Box(
                    Modifier.fillMaxHeight().width(current).align(Alignment.CenterStart)
                        .drawerDrag(metrics, width, { dragging = true }, { dragging = false; onStopChange(it) }),
                )
            }
        }

        // Drag-only edge grip, shown only in the closed state; not a stop, not a click target.
        if (showHandle && stop == DrawerStop.Closed) {
            val openSidebar = stringResource(R.string.open_sidebar)
            EdgeHandle(
                Modifier.align(Alignment.CenterStart).height(96.dp).width(HANDLE_WIDTH)
                    .drawerDrag(metrics, width, { dragging = true }, { dragging = false; onStopChange(it) })
                    .semantics { contentDescription = openSidebar },
                showGrip = !dragging,
            )
        }
    }
}

/** Horizontal px→dp drag; updates synchronously for a smooth follow, settles to a stop on release. */
@Composable
private fun Modifier.drawerDrag(
    metrics: DrawerMetrics,
    width: androidx.compose.runtime.MutableFloatState,
    onStart: () -> Unit,
    onEnd: (DrawerStop) -> Unit,
): Modifier {
    val density = LocalDensity.current
    return pointerInput(metrics) {
        detectHorizontalDragGestures(
            onDragStart = { onStart() },
            onDragEnd = { onEnd(metrics.nearest(width.floatValue.dp)) },
            onDragCancel = { onEnd(metrics.nearest(width.floatValue.dp)) },
        ) { change, delta ->
            change.consume()
            val dp = with(density) { delta.toDp().value }
            width.floatValue = (width.floatValue + dp).coerceIn(0f, metrics.full.value)
        }
    }
}

/** Slim edge grip (thumb-reachable), deliberately independent of the conversation guide rail. */
@Composable
private fun EdgeHandle(modifier: Modifier = Modifier, showGrip: Boolean = true) {
    val c = Dsh.colors
    Box(modifier, contentAlignment = Alignment.CenterStart) {
        if (showGrip) {
            Box(
                Modifier.padding(start = 7.dp).width(3.dp).height(38.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(c.labelCaption.copy(alpha = 0.42f)),
            )
        }
    }
}

/** Compact icon rail: the app's own icons and colors, no web chrome. */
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
