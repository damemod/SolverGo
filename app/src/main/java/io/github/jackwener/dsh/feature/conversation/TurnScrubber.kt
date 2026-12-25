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
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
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
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.elevated
import io.github.jackwener.dsh.core.session.Turn
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.ceil

/** Pure position math for the turn scrubber (unit-tested without Compose). */
internal object TurnScrubberMath {
    /** Index of the tick at [fraction] of the rail (0..1). */
    fun indexAt(fraction: Float, count: Int): Int =
        if (count <= 0) 0 else (fraction.coerceIn(0f, 1f) * (count - 1)).let { kotlin.math.round(it).toInt() }.coerceIn(0, count - 1)

    /** Fraction along the rail for tick [index] of [count]. */
    fun fractionOf(index: Int, count: Int): Float =
        if (count <= 1) 0f else index.coerceIn(0, count - 1).toFloat() / (count - 1)
}

/**
 * Full-height turn rail (README): a thin vertical line on the right edge with quiet ticks and a
 * moving position dot. One interaction model — no collapsed/expanded dual state machine:
 * - tap anywhere → jump to that turn;
 * - press and hold → preview that turn without jumping;
 * - drag freely → scrub continuously with a live preview and jump to each turn under the finger.
 * Tail-follow is stopped on the first interaction; the existing 回到底部 button brings it back.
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
    val leftEdge = style == io.github.jackwener.dsh.core.designsystem.TurnRailStyle.Edge
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val label = stringResource(R.string.turn_scrubber)
    var dragging by remember { mutableFloatStateOf(-1f) }
    var preview by remember { mutableIntStateOf(-1) }
    var selfScrollAt by remember { mutableLongStateOf(0L) }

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

    // Manual scrolling clears the transient preview; scrolls initiated here are ignored.
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { if (System.currentTimeMillis() - selfScrollAt > 350L && dragging < 0f) preview = -1 }
    }
    LaunchedEffect(preview, dragging) {
        if (preview >= 0 && dragging < 0f) { delay(2400); preview = -1 }
    }

    BoxWithConstraints(modifier.fillMaxSize().semantics { contentDescription = label }) {
        val topPad = 12.dp
        val bottomPad = 52.dp
        val trackHeight = (maxHeight - topPad - bottomPad).coerceAtLeast(120.dp)
        val trackWidth = 28.dp
        val inset = 8.dp
        val innerPx = with(density) { (trackHeight - inset * 2).coerceAtLeast(1.dp).toPx() }
        val insetPx = with(density) { inset.toPx() }

        fun fractionAt(yPx: Float): Float = ((yPx - insetPx) / innerPx).coerceIn(0f, 1f)
        fun jump(index: Int) {
            selfScrollAt = System.currentTimeMillis()
            scope.launch {
                val max = (listState.layoutInfo.totalItemsCount - 1).coerceAtLeast(0)
                listState.scrollToItem((turnOffset + index).coerceIn(0, max))
            }
        }
        fun select(fraction: Float, move: Boolean) {
            val index = TurnScrubberMath.indexAt(fraction, turns.size)
            preview = index
            dragging = fraction
            onScrubStart()
            if (move) jump(index)
        }

        val shownFraction = if (dragging >= 0f) dragging else currentFraction
        val shownIndex = if (preview in turns.indices) preview else TurnScrubberMath.indexAt(shownFraction, turns.size)
        val align = if (leftEdge) Alignment.CenterStart else Alignment.CenterEnd

        Box(
            Modifier.align(align).offset(y = topPad).width(trackWidth).height(trackHeight)
                .pointerInput(turns.size, turnOffset) {
                    detectVerticalDragGestures(
                        onDragStart = { p -> select(fractionAt(p.y), move = true) },
                        onDragEnd = { dragging = -1f },
                        onDragCancel = { dragging = -1f },
                    ) { change, dy ->
                        change.consume()
                        val next = (dragging + dy / innerPx).coerceIn(0f, 1f)
                        select(next, move = true)
                    }
                }
                .pointerInput(turns.size, turnOffset) {
                    detectTapGestures(
                        onTap = { p -> dragging = -1f; select(fractionAt(p.y), move = true) },
                        onLongPress = { p -> dragging = fractionAt(p.y); select(dragging, move = false) },
                    )
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val cx = size.width / 2f
                val top = insetPx
                val bottom = top + innerPx
                drawLine(c.borderL3, Offset(cx, top), Offset(cx, bottom), 1.5.dp.toPx(), cap = StrokeCap.Round)
                val maxDashes = (innerPx / (14.dp.toPx())).toInt().coerceIn(2, 14)
                val stride = ceil(turns.size.toDouble() / maxDashes).toInt().coerceAtLeast(1)
                for (i in (0 until turns.size step stride)) {
                    val y = top + TurnScrubberMath.fractionOf(i, turns.size) * innerPx
                    val on = i == shownIndex
                    val r = (if (on) 2.6.dp else 1.3.dp).toPx()
                    drawCircle(if (on) c.business else c.labelCaption.copy(alpha = 0.55f), r, Offset(cx, y))
                }
            }
        }

        if (preview in turns.indices) {
            val t = turns[preview]
            val userText = t.user?.text?.trim().orEmpty()
            val replyText = t.reply?.text?.trim().orEmpty()
            val previewY = topPad + inset + (trackHeight - inset * 2) * shownFraction
            val cardY = (previewY - 36.dp).coerceIn(8.dp, (maxHeight - 132.dp).coerceAtLeast(8.dp))
            Column(
                Modifier.align(Alignment.TopEnd).padding(end = 40.dp).offset(y = cardY)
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
