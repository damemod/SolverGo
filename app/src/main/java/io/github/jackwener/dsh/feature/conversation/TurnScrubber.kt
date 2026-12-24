package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.elevated
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.session.Turn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.roundToInt

/** Pure position math for the turn scrubber (unit-tested without Compose). */
internal object TurnScrubberMath {
    /** Index of the tick at [fraction] of the rail (0..1). */
    fun indexAt(fraction: Float, count: Int): Int =
        if (count <= 0) 0 else (fraction.coerceIn(0f, 1f) * (count - 1)).roundToInt().coerceIn(0, count - 1)

    /** Fraction along the rail for tick [index] of [count]. */
    fun fractionOf(index: Int, count: Int): Float =
        if (count <= 1) 0f else index.coerceIn(0, count - 1).toFloat() / (count - 1)
}

/**
 * Android turn navigator: a slim, low-key grip on the right edge expands into a taller rail whose
 * tick spacing grows with the number of turns (up to the available height). Each tick is a turn:
 * - tap a tick → jump to that turn;
 * - press and hold → preview that turn's user/reply text without jumping;
 * - drag the thumb → scrub continuously with a moving preview, release settles on that turn.
 * It only appears when there are at least two turns, never covers the reading column at rest, and
 * collapses itself after a short idle. Tail-follow is stopped on the first scrub/jump; the existing
 * 回到底部 button brings it back.
 */
@Composable
fun TurnScrubber(
    turns: List<Turn>,
    listState: LazyListState,
    turnOffset: Int,
    onScrubStart: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (turns.size < 2) return
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var expanded by remember { mutableStateOf(false) }
    var dragging by remember { mutableStateOf(false) }
    var dragFraction by remember { mutableFloatStateOf(0f) }
    var preview by remember { mutableIntStateOf(-1) }
    val label = stringResource(R.string.turn_scrubber)

    val currentTurn by remember {
        derivedStateOf {
            val raw = listState.firstVisibleItemIndex - turnOffset
            raw.coerceIn(0, turns.lastIndex).takeIf { raw >= 0 }
                ?: 0
        }
    }
    val currentFraction by remember {
        derivedStateOf {
            val raw = listState.firstVisibleItemIndex - turnOffset
            val clamped = raw.coerceIn(0, turns.lastIndex)
            val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex }
            val inside = if (raw in 0..turns.lastIndex && visible != null && visible.size > 0) {
                (listState.firstVisibleItemScrollOffset.toFloat() / visible.size).coerceIn(0f, 1f)
            } else 0f
            ((clamped + inside).coerceIn(0f, turns.lastIndex.toFloat()) / turns.lastIndex).coerceIn(0f, 1f)
        }
    }

    // Preview disappears after a moment; the expanded rail collapses a little later on idle.
    LaunchedEffect(preview, dragging) {
        if (preview >= 0 && !dragging) {
            delay(2400)
            preview = -1
        }
    }
    LaunchedEffect(expanded, dragging, preview) {
        if (expanded && !dragging && preview < 0) {
            delay(1800)
            if (!dragging && preview < 0) expanded = false
        }
    }

    BoxWithConstraints(modifier.fillMaxSize().semantics { contentDescription = label }) {
        val topPad = 16.dp
        val bottomPad = 56.dp
        val available = (maxHeight - topPad - bottomPad).coerceAtLeast(120.dp)
        // Comfortable tick spacing first; with many turns the rail grows to the available height.
        val railHeight = (16.dp * (turns.size - 1) + 32.dp).coerceIn(96.dp, available)
        val railTop = topPad + (available - railHeight) / 2
        val railWidth = 44.dp
        val inset = 10.dp
        val innerPx = with(density) { (railHeight - inset * 2).coerceAtLeast(1.dp).toPx() }
        val insetPx = with(density) { inset.toPx() }

        fun fractionAt(yPx: Float): Float = ((yPx - insetPx) / innerPx).coerceIn(0f, 1f)
        fun select(index: Int, fraction: Float) {
            preview = index
            dragFraction = fraction
            onScrubStart()
            scope.launch {
                val max = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                listState.scrollToItem((turnOffset + index).coerceIn(0, max))
            }
        }

        if (!expanded) {
            // Collapsed: a 40×64 dp touch target with a tiny quiet grip near the right edge.
            Box(
                Modifier.align(Alignment.CenterEnd).width(40.dp).height(64.dp)
                    .pressable({
                        dragFraction = currentFraction
                        preview = currentTurn
                        expanded = true
                    }, Radius.sm),
                contentAlignment = Alignment.CenterEnd,
            ) {
                Column(
                    Modifier.padding(end = 7.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    repeat(5) { Box(Modifier.width(2.dp).height(2.dp).clip(CircleShape).background(c.labelCaption.copy(alpha = 0.75f))) }
                }
            }
        } else {
            Box(
                Modifier.align(Alignment.TopEnd).offset(y = railTop).padding(end = 4.dp)
                    .width(railWidth).height(railHeight)
                    .pointerInput(turns.size, turnOffset) {
                        detectVerticalDragGestures(
                            onDragStart = { p ->
                                dragging = true
                                val f = fractionAt(p.y)
                                select(TurnScrubberMath.indexAt(f, turns.size), f)
                            },
                            onDragEnd = { dragging = false },
                            onDragCancel = { dragging = false },
                        ) { change, dragAmount ->
                            change.consume()
                            dragFraction = (dragFraction + dragAmount / innerPx).coerceIn(0f, 1f)
                            select(TurnScrubberMath.indexAt(dragFraction, turns.size), dragFraction)
                        }
                    }
                    .pointerInput(turns.size, turnOffset) {
                        detectTapGestures(
                            onTap = { p ->
                                val f = fractionAt(p.y)
                                select(TurnScrubberMath.indexAt(f, turns.size), f)
                            },
                            onLongPress = { p ->
                                val f = fractionAt(p.y)
                                dragFraction = f
                                preview = TurnScrubberMath.indexAt(f, turns.size)
                            },
                        )
                    },
            ) {
                val shownFraction = if (dragging || preview >= 0) dragFraction else currentFraction
                Canvas(Modifier.fillMaxSize()) {
                    val cx = size.width / 2f
                    val top = insetPx
                    val tickColor = c.labelCaption.copy(alpha = 0.7f)
                    val trackColor = c.borderL4
                    drawLine(trackColor, Offset(cx, top), Offset(cx, top + innerPx), 1.dp.toPx(), cap = StrokeCap.Round)
                    // Keep visual ticks at least ~9 dp apart; all turns stay reachable by tap/drag.
                    val maxTicks = ((innerPx / (9.dp.toPx())) + 1).toInt().coerceAtLeast(2)
                    val stride = java.lang.Math.max(1, ceil(turns.size.toDouble() / maxTicks).toInt())
                    for (i in 0 until turns.size step stride) {
                        val y = top + TurnScrubberMath.fractionOf(i, turns.size) * innerPx
                        drawLine(tickColor, Offset(cx - 4.dp.toPx(), y), Offset(cx + 4.dp.toPx(), y), 1.dp.toPx(), cap = StrokeCap.Round)
                    }
                    // Always mark the last turn.
                    val lastY = top + innerPx
                    drawLine(tickColor, Offset(cx - 4.dp.toPx(), lastY), Offset(cx + 4.dp.toPx(), lastY), 1.dp.toPx(), cap = StrokeCap.Round)
                    val y = top + shownFraction * innerPx
                    drawLine(c.labelPrimary, Offset(cx - 9.dp.toPx(), y), Offset(cx + 9.dp.toPx(), y), 2.5.dp.toPx(), cap = StrokeCap.Round)
                }
            }
        }

        if (preview in turns.indices) {
            val t = turns[preview]
            val userText = t.user?.text?.trim().orEmpty()
            val replyText = t.reply?.text?.trim().orEmpty()
            val previewY = railTop + inset + (railHeight - inset * 2) * dragFraction
            val cardY = (previewY - 36.dp).coerceIn(8.dp, (maxHeight - 132.dp).coerceAtLeast(8.dp))
            Column(
                Modifier.align(Alignment.TopEnd).padding(end = 52.dp).offset(y = cardY)
                    .widthIn(max = 240.dp).elevated(Radius.md, c.borderL3, 6.dp)
                    .clip(Radius.md).background(c.bgLayer2).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(R.string.turn_position, preview + 1, turns.size), style = DshType.xxs12m, color = c.labelTertiary)
                if (userText.isNotEmpty()) {
                    Text("${stringResource(R.string.turn_preview_user)} · ${userText.take(180)}", style = DshType.xs13,
                        color = c.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (replyText.isNotEmpty()) {
                    Text("${stringResource(R.string.turn_preview_reply)} · ${replyText.take(180)}", style = DshType.xs13,
                        color = c.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                if (userText.isEmpty() && replyText.isEmpty()) {
                    Text(stringResource(R.string.turn_preview_empty), style = DshType.xs13, color = c.labelTertiary)
                }
            }
        }
    }
}
