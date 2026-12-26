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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import io.github.jackwener.dsh.core.session.TurnStatus
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Pure position math for the turn scrubber (unit-tested without Compose). */
internal object TurnScrubberMath {
    fun indexAt(fraction: Float, count: Int): Int =
        if (count <= 0) 0 else (fraction.coerceIn(0f, 1f) * (count - 1)).let { kotlin.math.round(it).toInt() }.coerceIn(0, count - 1)

    fun fractionOf(index: Int, count: Int): Float =
        if (count <= 1) 0f else index.coerceIn(0, count - 1).toFloat() / (count - 1)
}

private enum class RailMode { Normal, Preview }

/**
 * The single left-edge full-height line with a moving O dot (README showcase). All turn-rail
 * gestures live on this one line:
 * - Normal mode: vertical swipe jumps between turns; tap jumps; long-press enters Preview mode.
 * - Preview mode: vertical swipe previews turns without switching the conversation; tap anywhere
 *   else on the screen returns to Normal mode.
 * The O dot follows scroll position or the finger — it is never a fixed decoration.
 */
@Composable
fun TurnScrubber(
    turns: List<Turn>,
    listState: LazyListState,
    turnOffset: Int,
    onScrubStart: () -> Unit,
    modifier: Modifier = Modifier,
    style: io.github.jackwener.dsh.core.designsystem.TurnRailStyle =
        io.github.jackwener.dsh.core.designsystem.TurnRailStyle.Edge,
) {
    if (style == io.github.jackwener.dsh.core.designsystem.TurnRailStyle.Off) return
    val leftEdge = style == io.github.jackwener.dsh.core.designsystem.TurnRailStyle.Edge
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val label = stringResource(R.string.turn_scrubber)
    var mode by remember { mutableStateOf(RailMode.Normal) }
    var dragging by remember { mutableFloatStateOf(-1f) }
    var preview by remember { mutableIntStateOf(-1) }
    var selfScrollAt by remember { mutableLongStateOf(0L) }

    val currentFraction by remember {
        derivedStateOf {
            if (turns.size < 2) 0f else {
                val raw = listState.firstVisibleItemIndex - turnOffset
                val clamped = raw.coerceIn(0, turns.lastIndex)
                val visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == listState.firstVisibleItemIndex }
                val inside = if (raw in 0..turns.lastIndex && visible != null && visible.size > 0) {
                    (listState.firstVisibleItemScrollOffset.toFloat() / visible.size).coerceIn(0f, 1f)
                } else 0f
                ((clamped + inside).coerceIn(0f, turns.lastIndex.toFloat()) / turns.lastIndex).coerceIn(0f, 1f)
            }
        }
    }

    fun exitPreview() {
        mode = RailMode.Normal
        dragging = -1f
        preview = -1
    }

    // Manual scrolling clears the transient preview (except scrolls caused by this rail).
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex to listState.firstVisibleItemScrollOffset }
            .collect { if (System.currentTimeMillis() - selfScrollAt > 350L && mode == RailMode.Normal) preview = -1 }
    }
    LaunchedEffect(preview, dragging, mode) {
        if (preview >= 0 && dragging < 0f && mode == RailMode.Normal) { delay(2400); preview = -1 }
    }

    BoxWithConstraints(modifier.fillMaxSize().semantics { contentDescription = label }) {
        val topPad = 72.dp // below status bar + top bar so the line never crosses ≡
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
            if (turns.size < 2) return
            val index = TurnScrubberMath.indexAt(fraction, turns.size)
            preview = index
            dragging = fraction
            onScrubStart()
            if (move) jump(index)
        }

        val shownFraction = if (dragging >= 0f) dragging else currentFraction
        val align = if (leftEdge) Alignment.CenterStart else Alignment.CenterEnd
        // Keep the gesture alive through the Normal→Preview transition on long-press: keying
        // pointerInput on `mode` would restart detection mid-touch and drop the first preview drag.
        val modeNow by rememberUpdatedState(mode)

        // Preview mode: a tap anywhere outside the rail returns to Normal mode.
        if (mode == RailMode.Preview) {
            Box(Modifier.fillMaxSize().pointerInput(Unit) {
                detectTapGestures { exitPreview() }
            })
        }

        // Axis arbitration with ProgressiveDrawer's horizontal edge drag: both detectors run in the
        // Initial pointer pass and only consume after their own axis touch slop, so a vertical gesture
        // claims turns while a horizontal gesture from the same left edge opens the sidebar.
        Box(
            Modifier.align(align).offset(y = topPad).width(trackWidth).height(trackHeight)
                .pointerInput(turns.size, turnOffset) {
                    detectVerticalDragGestures(
                        onDragStart = { p -> select(fractionAt(p.y), move = modeNow == RailMode.Normal) },
                        onDragEnd = { dragging = -1f },
                        onDragCancel = { dragging = -1f },
                    ) { change, dy ->
                        change.consume()
                        val next = (dragging + dy / innerPx).coerceIn(0f, 1f)
                        select(next, move = modeNow == RailMode.Normal)
                    }
                }
                .pointerInput(turns.size, turnOffset) {
                    detectTapGestures(
                        onTap = { p ->
                            if (modeNow == RailMode.Preview) exitPreview()
                            else { dragging = -1f; select(fractionAt(p.y), move = true) }
                        },
                        onLongPress = { p ->
                            if (turns.size < 2) return@detectTapGestures
                            mode = RailMode.Preview
                            dragging = fractionAt(p.y)
                            select(dragging, move = false)
                        },
                    )
                },
        ) {
            Canvas(Modifier.fillMaxSize()) {
                val cx = size.width / 2f
                val top = insetPx
                val bottom = top + innerPx
                // One neutral light per turn: the rail stays a faithful turn map even in long
                // conversations. Status colours appear only while actively scrubbing/previewing.
                drawLine(c.railLine.copy(alpha = 0.26f), Offset(cx, top), Offset(cx, bottom),
                    0.8.dp.toPx(), cap = StrokeCap.Round)
                if (turns.isNotEmpty()) {
                    val active = mode == RailMode.Preview || dragging >= 0f
                    for (i in turns.indices) {
                        val y = top + TurnScrubberMath.fractionOf(i, turns.size) * innerPx
                        val node = Offset(cx, y)
                        val status = turns[i].status
                        val statusColor = if (!active) null else when (status) {
                            TurnStatus.Failed -> c.error
                            TurnStatus.Running -> c.business
                            TurnStatus.MaxTokens -> c.warn
                            TurnStatus.Stopped -> c.warnLabel
                            TurnStatus.Steered -> c.info
                            TurnStatus.Completed -> null
                        }
                        val current = i == TurnScrubberMath.indexAt(shownFraction, turns.size)
                        if (!active && current) drawCircle(c.business.copy(alpha = 0.06f), 5.5.dp.toPx(), node)
                        drawCircle(
                            (statusColor ?: c.railDot).copy(alpha = if (active) 0.42f else if (current) 0.72f else 0.28f),
                            (if (active || current) 2.6f else 1.8f).dp.toPx(), node,
                        )
                        drawCircle(
                            (statusColor ?: c.railDot).copy(alpha = if (active) 0.72f else if (current) 0.9f else 0.42f),
                            (if (active || current) 1.1f else 0.8f).dp.toPx(), node,
                        )
                    }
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
                Modifier.align(Alignment.TopStart).padding(start = 36.dp).offset(y = cardY)
                    .widthIn(max = 240.dp).elevated(Radius.md, c.borderL3, 6.dp)
                    .clip(Radius.md).background(c.bgLayer2).padding(horizontal = 12.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(stringResource(R.string.turn_position, preview + 1, turns.size), style = DshType.xxs12m, color = c.labelTertiary)
                if (mode == RailMode.Preview) {
                    Text(stringResource(R.string.turn_preview_mode), style = DshType.xxxs11, color = c.labelTertiary)
                }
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
