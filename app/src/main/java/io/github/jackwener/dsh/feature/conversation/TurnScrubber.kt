package io.github.jackwener.dsh.feature.conversation

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.Modifier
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
import io.github.jackwener.dsh.core.designsystem.LocalReducedMotion
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.elevated
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.session.Turn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.min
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
    style: io.github.jackwener.dsh.core.designsystem.TurnRailStyle =
        io.github.jackwener.dsh.core.designsystem.TurnRailStyle.Right,
) {
    if (turns.size < 2 || style == io.github.jackwener.dsh.core.designsystem.TurnRailStyle.Off) return
    if (style == io.github.jackwener.dsh.core.designsystem.TurnRailStyle.Edge) {
        EdgeLineScrubber(turns, listState, turnOffset, onScrubStart, modifier)
        return
    }
    val c = Dsh.colors
    val reduced = LocalReducedMotion.current
    var expanded by remember { mutableStateOf(false) }
    val open by animateFloatAsState(if (expanded) 1f else 0f,
        if (reduced) androidx.compose.animation.core.snap() else tween(220, easing = FastOutSlowInEasing),
        label = "turn-rail")
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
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

    // Manual scrolling of the conversation collapses the expanded rail; scrolls initiated by
    // this scrubber are ignored so jumping to a turn does not immediately close it.
    var selfScrollAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { (_, _) ->
                if (System.currentTimeMillis() - selfScrollAt > 350L) {
                    expanded = false
                    preview = -1
                }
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
            selfScrollAt = System.currentTimeMillis()
            scope.launch {
                val max = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                listState.scrollToItem((turnOffset + index).coerceIn(0, max))
            }
        }

        // Collapsed rail also supports vertical scrubbing + preview; dragging past the end expands.
        var collapsedDrag by remember { mutableStateOf(false) }
        var overDrag by remember { mutableFloatStateOf(0f) }
        Box(
            Modifier.align(Alignment.CenterEnd).width(40.dp).height(64.dp)
                .then(if (!expanded) Modifier
                    .pointerInput(turns.size, turnOffset) {
                        detectVerticalDragGestures(
                            onDragStart = {
                                collapsedDrag = true
                                overDrag = 0f
                                dragFraction = currentFraction
                                preview = currentTurn
                                onScrubStart()
                            },
                            onDragEnd = { collapsedDrag = false; overDrag = 0f },
                            onDragCancel = { collapsedDrag = false; overDrag = 0f },
                        ) { change, dy ->
                            change.consume()
                            val next = dragFraction - dy / 110.dp.toPx()
                            val clamped = next.coerceIn(0f, 1f)
                            overDrag += kotlin.math.abs(clamped - next)
                            dragFraction = clamped
                            preview = TurnScrubberMath.indexAt(clamped, turns.size)
                            selfScrollAt = System.currentTimeMillis()
                            scope.launch {
                                val max = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                                listState.scrollToItem((turnOffset + preview).coerceIn(0, max))
                            }
                            if (overDrag > 28.dp.toPx()) expanded = true
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures {
                            dragFraction = currentFraction
                            preview = currentTurn
                            expanded = true
                        }
                    } else Modifier)
                .graphicsLayer { alpha = 1f - open },
            contentAlignment = Alignment.CenterEnd,
        ) {
                // A: five quiet dashes with the current one dark.
                Canvas(Modifier.padding(end = 9.dp).width(16.dp).height(46.dp)) {
                    val x = size.width / 2f
                    val top = 6.dp.toPx()
                    val inner = size.height - top * 2
                    val active = ((if (collapsedDrag) dragFraction else currentFraction).coerceIn(0f, 1f) * 4).roundToInt()
                    for (i in 0..4) {
                        val y = top + inner * (i / 4f)
                        val on = i == active
                        drawLine(if (on) c.labelSecondary else c.labelCaption.copy(alpha = 0.42f),
                            Offset(x - (if (on) 5.5.dp else 4.dp).toPx(), y),
                            Offset(x + (if (on) 5.5.dp else 4.dp).toPx(), y),
                            if (on) 1.9.dp.toPx() else 1.3.dp.toPx(), cap = StrokeCap.Round)
                    }
                }
            }
        Box(
            Modifier.align(Alignment.TopEnd).offset(y = railTop).padding(end = 4.dp)
                .width(railWidth).height(railHeight)
                .then(if (expanded) Modifier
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
                    } else Modifier)
                .graphicsLayer { alpha = open },
        ) {
                val shownFraction = if (dragging || preview >= 0) dragFraction else currentFraction
                Canvas(Modifier.fillMaxSize()) {
                    val cx = size.width / 2f
                    val top = insetPx
                    val bottom = top + innerPx
                    // Adaptive dash ladder with a soft edge wash so the rail melts into the page.
                    // Regular / milestone / active ticks have three distinct weights; capped count
                    // keeps a long conversation from turning into a centipede.
                    // C: even short dashes with the current one dark; adaptive count avoids a
                    // centipede on long conversations, gentle end fade blends into the page.
                    val maxDashes = (innerPx / (10.dp.toPx())).toInt().coerceIn(2, 12)
                    val stride = ceil(turns.size.toDouble() / maxDashes).toInt().coerceAtLeast(1)
                    val active = TurnScrubberMath.indexAt(shownFraction.coerceIn(0f, 1f), turns.size)
                    val marks = (0 until turns.size step stride).toSet() + active
                    for (i in marks.sorted()) {
                        val f = TurnScrubberMath.fractionOf(i, turns.size)
                        val y = top + f * innerPx
                        val on = i == active
                        val edge = minOf(1f, f / 0.10f, (1f - f) / 0.10f).coerceIn(0.45f, 1f)
                        val half = (if (on) 5.5.dp else 4.dp).toPx()
                        drawLine(if (on) c.labelSecondary else c.labelCaption.copy(alpha = 0.42f * edge),
                            Offset(cx - half, y), Offset(cx + half, y),
                            if (on) 1.9.dp.toPx() else 1.3.dp.toPx(), cap = StrokeCap.Round)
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

/** Left-edge line rail: the drawer's closed-state visual accent doubles as a vertical turn scrubber. */
@Composable
private fun EdgeLineScrubber(
    turns: List<Turn>,
    listState: LazyListState,
    turnOffset: Int,
    onScrubStart: () -> Unit,
    modifier: Modifier,
) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val label = stringResource(R.string.turn_scrubber)
    var preview by remember { mutableIntStateOf(-1) }
    val fraction by remember {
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
    LaunchedEffect(preview) {
        if (preview >= 0) { delay(2400); preview = -1 }
    }
    BoxWithConstraints(modifier.fillMaxSize().semantics { contentDescription = label }) {
        // Same 3×38 dp pill as the closed-state edge accent, with a moving dark core showing position.
        Box(
            Modifier.align(Alignment.CenterStart).width(32.dp).height(96.dp)
                .pointerInput(turns.size, turnOffset) {
                    var from = 0f
                    detectVerticalDragGestures(
                        onDragStart = { from = fraction; onScrubStart() },
                    ) { change, dy ->
                        change.consume()
                        from = (from - dy / 220.dp.toPx()).coerceIn(0f, 1f)
                        val idx = TurnScrubberMath.indexAt(from, turns.size)
                        preview = idx
                        scope.launch {
                            val max = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                            listState.scrollToItem((turnOffset + idx).coerceIn(0, max))
                        }
                    }
                },
            contentAlignment = Alignment.CenterStart,
        ) {
            Canvas(Modifier.padding(start = 7.dp).width(3.dp).height(38.dp)) {
                val r = 1.5.dp.toPx()
                drawLine(c.labelCaption.copy(alpha = 0.32f), Offset(r, 0f), Offset(r, size.height), 3.dp.toPx(), cap = StrokeCap.Round)
                val shown = if (preview >= 0) TurnScrubberMath.fractionOf(preview, turns.size) else fraction
                val y = shown * (size.height - 10.dp.toPx()) + 5.dp.toPx()
                drawLine(c.labelPrimary.copy(alpha = 0.74f), Offset(r, (y - 5.dp.toPx()).coerceAtLeast(0f)),
                    Offset(r, (y + 5.dp.toPx()).coerceAtMost(size.height)), 3.dp.toPx(), cap = StrokeCap.Round)
            }
        }
        if (preview in turns.indices) {
            val t = turns[preview]
            val userText = t.user?.text?.trim().orEmpty()
            val replyText = t.reply?.text?.trim().orEmpty()
            Column(
                Modifier.align(Alignment.TopStart).padding(start = 24.dp).offset(y = 96.dp)
                    .widthIn(max = 220.dp).elevated(Radius.md, c.borderL3, 6.dp)
                    .clip(Radius.md).background(c.bgLayer2).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(R.string.turn_position, preview + 1, turns.size), style = DshType.xxs12m, color = c.labelTertiary)
                if (userText.isNotEmpty()) Text("${stringResource(R.string.turn_preview_user)} · ${userText.take(180)}", style = DshType.xs13,
                    color = c.labelPrimary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (replyText.isNotEmpty()) Text("${stringResource(R.string.turn_preview_reply)} · ${replyText.take(180)}", style = DshType.xs13,
                    color = c.labelSecondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
