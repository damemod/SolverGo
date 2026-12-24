package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.Whale
import io.github.jackwener.dsh.core.designsystem.pressable
import kotlinx.coroutines.launch

/** Three translation stops: closed (conversation full width), compact rail, full sidebar. */
enum class DrawerStop { Closed, Rail, Full }

/**
 * Drawer widths derived from the real window instead of one hardcoded phone size: the rail takes
 * roughly a fifth of the width (bounded for touch targets), and the full sidebar keeps a sliver of
 * the conversation visible on small phones while staying at 300 dp on ordinary and large phones.
 */
data class DrawerMetrics(val rail: Dp, val full: Dp) {
    fun width(stop: DrawerStop): Dp = when (stop) {
        DrawerStop.Closed -> 0.dp
        DrawerStop.Rail -> rail
        DrawerStop.Full -> full
    }

    fun nearest(width: Dp): DrawerStop = when {
        width < rail / 2 -> DrawerStop.Closed
        width < (rail + full) / 2 -> DrawerStop.Rail
        else -> DrawerStop.Full
    }

    companion object {
        fun of(windowWidth: Dp): DrawerMetrics {
            val rail = (windowWidth * 0.18f).coerceIn(64.dp, 80.dp)
            val leaveVisible = (windowWidth - 48.dp).coerceAtLeast(0.dp)
            val full = (windowWidth * 0.85f).coerceIn(240.dp, 300.dp).coerceAtMost(leaveVisible)
            return DrawerMetrics(rail, full)
        }
    }
}

private const val SETTLE_MS = 220
/** Touchable width of the closed-state grip; the visible dots stay narrow at its left edge. */
private val HANDLE_WIDTH = 24.dp

/**
 * Three-stop progressive sidebar, full translation (no overlay / no scrim): closed, icon rail and
 * full sidebar. A single [Animatable] width drives both the drawer and the conversation's offset,
 * so the conversation keeps its width and slides rather than reflowing. Dragging follows the finger
 * (px→dp); release settles to the nearest stop with a plain tween (no spring, no overshoot).
 *
 * The slim edge handle is an independent overlay affordance shown only while closed — it is not a
 * sidebar stop and does not occupy layout width.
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
        val width = remember(metrics) { Animatable(metrics.width(stop).value) }
        var dragging by remember { mutableStateOf(false) }
        val c = Dsh.colors
        val current = Dp(width.value)

        LaunchedEffect(stop, dragging, metrics) {
            if (!dragging) width.animateTo(metrics.width(stop).value, tween(SETTLE_MS, easing = FastOutSlowInEasing))
        }

        // Conversation translates with the drawer; at Closed it keeps the full width. Offset
        // (not start padding) avoids squeezing the conversation into the remaining width.
        Box(Modifier.fillMaxSize().offset(x = current)) { content() }

        if (current > 0.dp) {
            Box(
                Modifier.fillMaxHeight().width(current)
                    .clip(RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp))
                    .background(c.sidebar),
            ) {
                // Fixed widths keep the rail / full content from reflowing while the drawer reveals;
                // the parent clips it as the width grows.
                when {
                    current <= metrics.rail -> Box(
                        Modifier.requiredWidth(metrics.rail).fillMaxHeight(),
                    ) { railContent { onStopChange(DrawerStop.Full) } }
                    else -> Box(
                        Modifier.requiredWidth(metrics.full).fillMaxHeight(),
                    ) { drawerContent { onStopChange(DrawerStop.Closed) } }
                }
                // Drag strip on top along the trailing edge for pulling the drawer back closed.
                Box(
                    Modifier.fillMaxHeight().width(16.dp).align(Alignment.CenterEnd)
                        .drawerDrag(metrics, width, { dragging = true }, { dragging = false; onStopChange(it) }),
                )
            }
        }

        // Independent overlay affordance, shown only in the closed state (not at rail / full):
        // no background, no layout width, just a quiet grip. Kept composed through the drag because
        // the drag gesture itself lives on it.
        if (stop == DrawerStop.Closed) {
            val openSidebar = stringResource(R.string.open_sidebar)
            EdgeHandle(
                Modifier.align(Alignment.CenterStart).height(72.dp).width(HANDLE_WIDTH)
                    .drawerDrag(metrics, width, { dragging = true }, { dragging = false; onStopChange(it) })
                    .pressable({ onStopChange(DrawerStop.Rail) })
                    .semantics { contentDescription = openSidebar },
                showGrip = !dragging,
            )
        }
    }
}

/** Horizontal px→dp drag on the drawer edge; settles to a stop on release. */
@Composable
private fun Modifier.drawerDrag(
    metrics: DrawerMetrics,
    width: Animatable<Float, AnimationVector1D>,
    onStart: () -> Unit,
    onEnd: (DrawerStop) -> Unit,
): Modifier {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    return pointerInput(Unit) {
        detectHorizontalDragGestures(
            onDragStart = { onStart() },
            onDragEnd = { onEnd(metrics.nearest(Dp(width.value))) },
            onDragCancel = { onEnd(metrics.nearest(Dp(width.value))) },
        ) { change, delta ->
            change.consume()
            val dp = with(density) { delta.toDp().value }
            scope.launch { width.snapTo((width.value + dp).coerceIn(0f, metrics.full.value)) }
        }
    }
}

/** Slim edge grip (thumb-reachable), independent of the sidebar list. */
@Composable
private fun EdgeHandle(modifier: Modifier = Modifier, showGrip: Boolean = true) {
    val c = Dsh.colors
    Box(modifier, contentAlignment = Alignment.CenterStart) {
        if (showGrip) {
            Column(
                Modifier.height(48.dp).padding(start = 5.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                repeat(5) { Box(Modifier.width(2.dp).height(2.dp).clip(RoundedCornerShape(1.dp)).background(c.labelCaption)) }
            }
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
        Modifier.fillMaxHeight().fillMaxWidth().background(c.sidebar)
            .statusBarsPadding().navigationBarsPadding().padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Whale(width = 24.dp)
        IconBtn(R.drawable.dsw_new_chat_outline, onNew, size = 36.dp, iconSize = 16.dp,
            contentDescription = stringResource(R.string.new_session))
        IconBtn(R.drawable.dsw_flat_list_outline, onSessions, size = 36.dp, iconSize = 16.dp,
            contentDescription = stringResource(R.string.sessions))
        IconBtn(R.drawable.dsw_clock_outline, onAutomation, size = 36.dp, iconSize = 16.dp,
            contentDescription = stringResource(R.string.automation))
        Spacer(Modifier.weight(1f))
        IconBtn(R.drawable.dsw_sliders_two_outline, onSettings, size = 36.dp, iconSize = 16.dp,
            contentDescription = stringResource(R.string.settings))
    }
}
