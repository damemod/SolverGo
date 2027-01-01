package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import kotlinx.coroutines.launch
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
     * Asymmetric hysteresis: a fast flick closes outright / opens to Full, a pull past the rail band
     * commits to Full, and a retract from Full parks at the rail once it has travelled half of the
     * overlay's range (`park`) — the whole width used to be required, which made collapsing the
     * overlay feel stuck. `rail` is a rest state, not a required waypoint: Closed → Full lands on
     * Full directly, and the rail is only entered when the drag itself stops in the rail band.
     *
     * Release semantics (P-UX-12): a rightward flick opens Full only as an outward pull — retracting
     * Full with residual rightward velocity must park at the rail instead of bouncing back open, and
     * a zero-displacement jitter at the rail (velocity without travel) must not open Full either.
     * Closing the rail is a short, light gesture: 12 dp of leftward travel or any leftward flick.
     */
    fun snap(width: Dp, velocityDpPerSec: Float = 0f, from: DrawerStop = DrawerStop.Closed): DrawerStop {
        if (velocityDpPerSec < -FLICK_DP_S) return DrawerStop.Closed
        val w = width.value
        val r = rail.value
        val f = full.value
        // Closing needs the drawer nearly gone; opening commits once past the rail band; retracting
        // from Full only needs half the overlay travel.
        val park = (r + f) / 2f
        // A rightward flick opens the full panel only as an outward pull: from Closed the drawer has
        // travelled to the rail; from Rail it must have moved past the rail's rest width (velocity
        // with zero travel at the rail is a release jitter); from Full the panel is retracting, so
        // rightward velocity alone never re-opens it — the park rule below decides.
        if (velocityDpPerSec > FLICK_DP_S) {
            val outward = when (from) {
                DrawerStop.Closed -> w >= r
                DrawerStop.Rail -> w > r
                DrawerStop.Full -> false
            }
            if (outward) return DrawerStop.Full
        }
        if (w < r * 0.5f) return DrawerStop.Closed
        if (from == DrawerStop.Full) return if (w < park) DrawerStop.Rail else DrawerStop.Full
        // Closing the rail must not require dragging a quarter of it away: 12 dp is enough, and any
        // leftover pull below the threshold bounces gently back to the rail.
        if (from == DrawerStop.Rail && w <= r - CLOSE_RAIL_DP.value) return DrawerStop.Closed
        return if (w > r + COMMIT_DP.value) DrawerStop.Full else DrawerStop.Rail
    }

    companion object {
        const val FLICK_DP_S = 180f
        val COMMIT_DP = 24.dp
        val CLOSE_RAIL_DP = 12.dp
        /** One Back from any open drawer closes it fully: Rail and Full both land on Closed (§2.2). */
        fun backTarget(from: DrawerStop): DrawerStop = DrawerStop.Closed
        fun of(windowWidth: Dp): DrawerMetrics {
            val rail = (windowWidth * 0.18f).coerceIn(64.dp, 80.dp)
            val full = (windowWidth * 0.85f).coerceIn(240.dp, 300.dp)
                .coerceAtMost((windowWidth - 48.dp).coerceAtLeast(rail))
            return DrawerMetrics(rail, full)
        }
    }
}

private fun overlayFractionOf(widthPx: Float, railPx: Float, fullPx: Float) =
    if (fullPx > railPx) ((widthPx - railPx) / (fullPx - railPx)).coerceIn(0f, 1f) else 0f

/**
 * Gesture-first three-stop drawer (README drawer.webp):
 * - one fixed full-screen gesture layer owns horizontal drags through the Initial pointer pass, so
 *   sidebar rows keep receiving normal taps/clicks and the drag surface never shrinks mid-gesture;
 * - the conversation reflows only at a resting rail; the rail and the full overlay are separate
 *   surfaces, so opening to Full never drags the rail out in front and the two never share taps;
 * - a single [Animatable] drives width; every frame is consumed inside layout/graphicsLayer lambdas
 *   so an animation or drag causes zero recomposition.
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
        val density = LocalDensity.current
        val railPx = with(density) { metrics.rail.roundToPx() }
        val fullPx = with(density) { metrics.full.roundToPx() }
        val targetPx = with(density) { metrics.width(stop).roundToPx().toFloat() }
        // One continuous width value for drags and settle animations; never read in composition.
        val width = remember(metrics) { Animatable(targetPx) }
        var dragging by remember { mutableStateOf(false) }
        // Release velocity of the last drag (dp/s), handed to the settle so the drawer keeps moving
        // the way the finger left it instead of restarting from rest. Plain holder: it is read only
        // by the settle effect, never in composition, so it must not be Compose state.
        val settleDp = remember { floatArrayOf(0f) }
        val c = Dsh.colors
        val reduced = LocalReducedMotion.current
        LaunchedEffect(stop, targetPx, dragging, reduced) {
            if (!dragging && width.value != targetPx) {
                val vu = settleDp[0].coerceIn(-2500f, 2500f) * density.density
                settleDp[0] = 0f
                if (reduced) width.snapTo(targetPx)
                else width.animateTo(targetPx,
                    animationSpec = spring(Spring.DampingRatioNoBouncy, Spring.StiffnessMediumLow, 1f),
                    initialVelocity = vu)
            }
        }
        // The page reflows into the remaining width only once the rail is actually at rest. During a
        // drag or a settle it keeps its full width and is merely translated: measuring it at
        // (width - rail) left a gap on the right edge and reflowed the conversation every frame.
        // derivedStateOf keeps the per-frame width read out of composition: one flip per settle.
        val railSettled by remember(metrics, stop, dragging) {
            derivedStateOf { stop == DrawerStop.Rail && !dragging && width.value >= railPx - 0.5f }
        }
        val contentInset = if (railSettled) railPx else 0
        // The rail is a rest state: compose it only while it is the stop, so an invisible rail never
        // takes taps under the full overlay and Closed → Full never drags the rail out first.
        val railShown = stop == DrawerStop.Rail
        // The panel follows the finger unless the drag is a rail-anchored one still inside the rail
        // band (there the rail itself is the surface), and it stays composed through a Full → Rail
        // settle so the collapse shrinks instead of cutting. derivedStateOf keeps the per-frame width
        // read out of composition: it notifies only when the test flips.
        val panelShown by remember(metrics, stop, dragging) {
            derivedStateOf {
                val w = width.value
                when {
                    stop == DrawerStop.Rail && w <= railPx + 0.5f -> false
                    dragging || stop == DrawerStop.Full -> true
                    else -> w > railPx + 0.5f
                }
            }
        }

        Box(
            Modifier.fillMaxSize().drawerDrag(
                metrics = metrics,
                width = width,
                from = stop,
                onStart = { dragging = true },
                onEnd = { next, vel -> dragging = false; settleDp[0] = vel; onStopChange(next) },
            ),
        ) {
            // The page never shrinks below the remaining width: it is translated by at most the rail.
            Box(
                Modifier.fillMaxSize().layout { measurable, constraints ->
                    val inner = constraints.copy(minWidth = 0, maxWidth = (constraints.maxWidth - contentInset).coerceAtLeast(0))
                    val placeable = measurable.measure(inner)
                    layout(constraints.maxWidth, constraints.maxHeight) {
                        placeable.place(with(density) { metrics.contentOffset(width.value.toDp()).roundToPx() }, 0)
                    }
                },
            ) { content() }

            // Composition is driven only by stable state (dragging / stop); every per-frame width
            // read happens inside layout/graphicsLayer lambdas so dragging never recomposes content.
            if (railShown) {
                // The rail is the surface for rail-band drags; past the rail band the panel covers it.
                Box(
                    // The clip must wrap the size-overriding layout: inside it the layer was sized by
                    // the fixed content width, so the rail popped out at full width on the first
                    // drag frame instead of growing with the finger.
                    Modifier.fillMaxHeight().clipToBounds().layout { measurable, constraints ->
                        val w = min(width.value, railPx.toFloat()).roundToInt().coerceIn(0, railPx)
                        val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = railPx))
                        layout(w, constraints.maxHeight) { placeable.place(0, 0) }
                    },
                ) {
                    Box(Modifier.requiredWidth(metrics.rail).fillMaxHeight()) {
                        Box(Modifier.fillMaxSize().background(c.bgBase).border(io.github.jackwener.dsh.core.designsystem.Hairline, c.borderL1))
                        railContent { onStopChange(DrawerStop.Full) }
                    }
                }
            }
            if (panelShown) {
                // The scrim fades in over the drag's second half; it only takes taps at a resting Full.
                val scrimSource = remember { MutableInteractionSource() }
                val close by rememberUpdatedState(onStopChange)
                Box(
                    Modifier.fillMaxSize()
                        .graphicsLayer { alpha = overlayFractionOf(width.value, railPx.toFloat(), fullPx.toFloat()) }
                        .background(c.scrim)
                        .clickable(interactionSource = scrimSource, indication = null, enabled = stop == DrawerStop.Full && !dragging) {
                            close(DrawerStop.Rail)
                        },
                )
                Box(
                    Modifier.fillMaxHeight().clipToBounds().layout { measurable, constraints ->
                        // The panel is anchored at the left edge and covers the rail as it opens, so
                        // its visible width is the drawer width itself (clamped to the panel width).
                        // Reporting (width - rail) here left the right 80dp outside the hit region:
                        // taps on it fell through to the conversation buttons underneath.
                        val w = min(width.value, fullPx.toFloat()).roundToInt().coerceIn(0, fullPx)
                        val placeable = measurable.measure(constraints.copy(minWidth = 0, maxWidth = fullPx))
                        layout(w, constraints.maxHeight) { placeable.place(0, 0) }
                    },
                ) {
                    Box(
                        Modifier.requiredWidth(metrics.full).fillMaxHeight()
                            .clip(Radius.xl.copy(topStart = CornerSize(0.dp), bottomStart = CornerSize(0.dp)))
                            .graphicsLayer {
                                shadowElevation = 12.dp.toPx()
                            },
                    ) {
                        Box(Modifier.fillMaxSize().background(c.sidebar))
                        drawerContent { onStopChange(DrawerStop.Rail) }
                    }
                }
            }
        }
    }
}

/**
 * One stable full-screen horizontal drag detector. It only consumes once the horizontal slop is
 * passed, so taps on children still land, while any horizontal drag from anywhere pulls the drawer;
 * vertical gestures are claimed by the rail / lists before the horizontal slop.
 */
@Composable
private fun Modifier.drawerDrag(
    metrics: DrawerMetrics,
    width: Animatable<Float, androidx.compose.animation.core.AnimationVector1D>,
    from: DrawerStop,
    onStart: () -> Unit,
    onEnd: (DrawerStop, Float) -> Unit,
): Modifier {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    val onStartNow = rememberUpdatedState(onStart)
    val onEndNow = rememberUpdatedState(onEnd)
    val fromNow = rememberUpdatedState(from)
    return pointerInput(metrics) {
        var lastAt = 0L
        var velocity = 0f
        // Drag width accumulated synchronously: snapping off the Animatable's value read the width
        // before the queued snapTo calls had run, so the last few dp of a gesture were ignored and
        // the release could pick the wrong stop.
        var dragWidth = 0f
        detectHorizontalDragGestures(
            onDragStart = { _ ->
                lastAt = 0L
                velocity = 0f
                dragWidth = width.value
                onStartNow.value()
            },
            onDragEnd = {
                if (System.currentTimeMillis() - lastAt > 80L) velocity = 0f
                onEndNow.value(metrics.snap(dragWidth.dp, velocity, fromNow.value), velocity)
            },
            onDragCancel = { onEndNow.value(metrics.snap(dragWidth.dp, 0f, fromNow.value), 0f) },
        ) { change, delta ->
            change.consume()
            val dp = with(density) { delta.toDp().value }
            val dt = change.uptimeMillis - lastAt
            if (lastAt > 0L && dt in 4L..100L) {
                velocity = velocity * 0.6f + (dp / dt) * 1000f * 0.4f
            }
            lastAt = change.uptimeMillis
            dragWidth = (dragWidth + dp).coerceIn(0f, metrics.full.value)
            scope.launch { width.snapTo(dragWidth) }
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
    onPlugins: () -> Unit = {},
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
                contentDescription = stringResource(R.string.engine_and_perms))
        }
        Box(borderedTile.pressable(onPlugins, circle), contentAlignment = Alignment.Center) {
            DIcon(R.drawable.dsw_cordis_plugin_outline, size = 18.dp, tint = c.labelSecondary,
                contentDescription = stringResource(R.string.drawer_plugins))
        }
        Spacer(Modifier.weight(1f))
        Box(borderedTile.pressable(onSettings, circle), contentAlignment = Alignment.Center) {
            DIcon(R.drawable.dsw_sliders_two_outline, size = 18.dp, tint = c.labelSecondary,
                contentDescription = stringResource(R.string.settings))
        }
    }
}
