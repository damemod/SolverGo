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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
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
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.pressable
import kotlinx.coroutines.launch

/** Two translation stops: fully closed (0 dp, conversation full width) and open (full sidebar). */
enum class DrawerStop(val width: Dp) {
    Closed(0.dp), Open(300.dp);
    companion object {
        fun nearest(width: Dp): DrawerStop = if (width < (Closed.width + Open.width) / 2) Closed else Open
    }
}

private const val SETTLE_MS = 220
private val HANDLE_WIDTH = 14.dp

/**
 * Full-translation sidebar with no overlay and no intermediate rail: a single [Animatable] width
 * drives both the drawer and the conversation's start padding, so the conversation is never covered.
 * Dragging follows the finger (px→dp); release settles to the nearest stop with a plain tween
 * (no spring, no overshoot). The slim edge handle is an independent overlay affordance when closed —
 * it is not a sidebar stop and does not occupy layout space.
 */
@Composable
fun ProgressiveDrawer(
    stop: DrawerStop,
    onStopChange: (DrawerStop) -> Unit,
    drawerContent: @Composable (onClose: () -> Unit) -> Unit,
    content: @Composable () -> Unit,
) {
    val width = remember { Animatable(stop.width.value) }
    var dragging by remember { mutableStateOf(false) }
    val c = Dsh.colors
    val current = Dp(width.value)

    LaunchedEffect(stop, dragging) {
        if (!dragging) width.animateTo(stop.width.value, tween(SETTLE_MS, easing = FastOutSlowInEasing))
    }

    Box(Modifier.fillMaxSize()) {
        // Conversation translates with the drawer; at Closed it occupies the full width.
        Box(Modifier.fillMaxSize().padding(start = current)) { content() }

        if (current > 0.dp) {
            Box(
                Modifier.fillMaxHeight().width(current)
                    .clip(RoundedCornerShape(topEnd = 20.dp, bottomEnd = 20.dp))
                    .background(c.sidebar),
            ) {
                // Drag strip along the trailing edge for pulling the drawer back closed.
                Box(
                    Modifier.fillMaxHeight().width(16.dp).align(Alignment.CenterEnd)
                        .drawerDrag(width, { dragging = true }, { dragging = false; onStopChange(it) }),
                )
                drawerContent { onStopChange(DrawerStop.Closed) }
            }
        }

        // Independent edge affordance when closed: no background, no layout width, just a quiet grip.
        if (current < 40.dp) {
            EdgeHandle(
                Modifier.align(Alignment.CenterStart).fillMaxHeight().width(HANDLE_WIDTH)
                    .drawerDrag(width, { dragging = true }, { dragging = false; onStopChange(it) })
                    .pressable({ onStopChange(DrawerStop.Open) }),
            )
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
            scope.launch { width.snapTo((width.value + dp).coerceIn(0f, DrawerStop.Open.width.value)) }
        }
    }
}

/** Slim edge grip (thumb-reachable), independent of the sidebar list. */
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
