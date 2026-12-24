package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.Whale
import io.github.jackwener.dsh.core.designsystem.pressable

/** The three translation stops of the sidebar. */
enum class DrawerStop(val width: Dp) {
    Edge(14.dp), Rail(72.dp), Full(300.dp);
    companion object {
        fun nearest(width: Dp): DrawerStop = when {
            width < (Edge.width + Rail.width) / 2 -> Edge
            width < (Rail.width + Full.width) / 2 -> Rail
            else -> Full
        }
    }
}

private const val SETTLE_MS = 220

/**
 * Three-stop progressive sidebar, full translation (no overlay / no scrim):
 * - edge handle (14 dp): a slim grip at the left edge, reachable by thumb;
 * - rail (72 dp): icons only, conversation shifts right by the same amount;
 * - full (300 dp): the complete sidebar, conversation shifts right by the same amount.
 *
 * A single [Animatable] width drives both the drawer and the conversation's start padding, so the
 * movement is continuous with no covering layer and no visual jump. Dragging snaps to the finger;
 * release settles to the nearest stop with a plain tween (no spring, no overshoot).
 */
@Composable
fun ProgressiveDrawer(
    stop: DrawerStop,
    onStopChange: (DrawerStop) -> Unit,
    drawerContent: @Composable (onClose: () -> Unit) -> Unit,
    railContent: @Composable (onOpen: () -> Unit) -> Unit,
    content: @Composable () -> Unit,
) {
    val width = remember { Animatable(stop.width.value) }
    val scope = rememberCoroutineScope()
    var dragging by remember { mutableStateOf(false) }
    val c = Dsh.colors
    val current = Dp(width.value)

    LaunchedEffect(stop, dragging) {
        if (!dragging) width.animateTo(stop.width.value, tween(SETTLE_MS, easing = FastOutSlowInEasing))
    }

    Box(Modifier.fillMaxSize()) {
        // Content translates with the drawer; never covered.
        Box(Modifier.fillMaxSize().padding(start = current)) { content() }

        Box(
            Modifier.fillMaxHeight().width(current)
                .clip(RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp))
                .background(c.sidebar),
        ) {
            // Drag strip along the trailing edge works at every width.
            Box(
                Modifier.fillMaxHeight().width(16.dp).align(Alignment.CenterEnd)
                    .drawerDrag(width, { dragging = true }, { dragging = false; onStopChange(it) }),
            )
            when {
                current < 44.dp -> EdgeHandle(
                    Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(DrawerStop.Edge.width)
                        .drawerDrag(width, { dragging = true }, { dragging = false; onStopChange(it) })
                        .pressable({ onStopChange(DrawerStop.Rail) }),
                )
                current < 150.dp -> railContent { onStopChange(DrawerStop.Full) }
                else -> drawerContent { onStopChange(DrawerStop.Edge) }
            }
        }
    }
}

/** Horizontal px→dp drag on the drawer edge; settles to a stop on release. */
@Composable
private fun Modifier.drawerDrag(
    width: Animatable<Float, AnimationVector1D>,
    onStart: () -> Unit,
    onEnd: (DrawerStop) -> Unit,
): Modifier {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    return pointerInput(Unit) {
        detectHorizontalDragGestures(
            onDragStart = { onStart() },
            onDragEnd = { onEnd(DrawerStop.nearest(Dp(width.value))) },
            onDragCancel = { onEnd(DrawerStop.nearest(Dp(width.value))) },
        ) { change, delta ->
            change.consume()
            val dp = with(density) { delta.toDp().value }
            scope.launch { width.snapTo((width.value + dp).coerceIn(DrawerStop.Edge.width.value, DrawerStop.Full.width.value)) }
        }
    }
}

/** Slim edge grip (thumb-reachable, ~60% down the screen) with a quiet vertical dotted handle. */
@Composable
private fun EdgeHandle(modifier: Modifier = Modifier) {
    val c = Dsh.colors
    Box(modifier, contentAlignment = Alignment.Center) {
        Column(
            Modifier.height(72.dp).padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            repeat(5) { Box(Modifier.width(2.dp).height(2.dp).clip(RoundedCornerShape(1.dp)).background(c.labelCaption)) }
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
    onSearch: () -> Unit,
    onExpand: () -> Unit,
) {
    val c = Dsh.colors
    Column(
        Modifier.fillMaxHeight().width(DrawerStop.Rail.width).background(c.sidebar).statusBarsPadding().padding(vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Whale(width = 24.dp)
        IconBtn(R.drawable.dsw_plus_outline, onNew, size = 36.dp, iconSize = 16.dp, contentDescription = null)
        IconBtn(R.drawable.dsw_new_chat_outline, onSessions, size = 36.dp, iconSize = 16.dp, contentDescription = null)
        IconBtn(R.drawable.dsw_clock_outline, onAutomation, size = 36.dp, iconSize = 16.dp, contentDescription = null)
        IconBtn(R.drawable.dsw_search_outline, onSearch, size = 36.dp, iconSize = 16.dp, contentDescription = null)
        Spacer(Modifier.weight(1f))
        IconBtn(R.drawable.dsw_sliders_two_outline, onSettings, size = 36.dp, iconSize = 16.dp, contentDescription = null)
        IconBtn(R.drawable.dsw_chevron_right_outline, onExpand, size = 36.dp, iconSize = 16.dp, contentDescription = null)
    }
}
