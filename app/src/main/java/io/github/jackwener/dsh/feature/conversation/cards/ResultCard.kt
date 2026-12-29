package io.github.jackwener.dsh.feature.conversation.cards

import android.widget.Toast
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.Card
import io.github.jackwener.dsh.core.capability.CardAction
import io.github.jackwener.dsh.core.capability.UndoLedger
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DshTile
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.DshSize
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.Chevron
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.session.Block
import kotlinx.serialization.json.JsonObject
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * A tool call's result card (docs/RESULT-CARDS.md): the type's own body in one shared frame, then its actions.
 * [turnEnd]: when the call's turn ended (null while it runs), for the undo window; [undo]: offer 撤销 at all
 * (not in the inspector).
 */
@Composable
fun ResultCard(t: Block.Tool, turnEnd: Long?, modifier: Modifier = Modifier, undo: Boolean = true) {
    val card = t.card ?: return
    ResultCard(card, t.callId, t.undone, turnEnd, modifier, undo)
}

/**
 * Unified result presentation: every result starts as a one-line bar and expands into a card on tap
 * (docs/RESULT-CARDS.md §4). Light and dark share the same structure.
 */
@Composable
fun ResultEntry(t: Block.Tool, turnEnd: Long?, modifier: Modifier = Modifier, undo: Boolean = true) {
    val card = t.card ?: return
    ResultEntry(card, t.callId, t.undone, turnEnd, modifier, undo, args = t.args)
}

@Composable
fun ResultEntry(card: Card, callId: String, undone: Boolean, turnEnd: Long?, modifier: Modifier = Modifier, undo: Boolean = true,
                args: JsonObject? = null) {
    var expanded by rememberSaveable(callId) { mutableStateOf(false) }
    if (expanded) ResultCard(card, callId, undone, turnEnd, modifier, undo, collapsible = true, onCollapse = { expanded = false },
        args = args)
    else ResultBar(card, callId, undone, turnEnd, modifier) { expanded = true }
}

/** Default folded state for a state-change result: one quiet row with title, value, status and chevron. */
@Composable
private fun ResultBar(card: Card, callId: String, undone: Boolean, turnEnd: Long?, modifier: Modifier = Modifier, onExpand: () -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    val description = remember(card, undone) { CardText.describe(context, card, undone) }
    val title = CardText.barTitle(context, card)
    val value = CardText.barValue(context, card)
    val status = CardText.barStatus(card, undone)
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    if (turnEnd != null) LaunchedEffect(turnEnd) {
        val limit = turnEnd + 7 * 24 * 60 * 60_000L
        while (System.currentTimeMillis() < limit) {
            // Tick only as fast as the displayed unit changes: seconds/minutes, hours, then days.
            val elapsed = (System.currentTimeMillis() - turnEnd).coerceAtLeast(0L)
            val unitMs = when (CardTime.bucket(elapsed)) {
                CardTime.Bucket.JustNow, CardTime.Bucket.Minutes -> 60_000L
                CardTime.Bucket.Hours -> 3_600_000L
                CardTime.Bucket.Days -> 86_400_000L
            }
            delay((unitMs - elapsed % unitMs).coerceAtLeast(1_000L))
            now = System.currentTimeMillis()
        }
    }
    Row(
        modifier.fillMaxWidth().widthIn(max = 600.dp).heightIn(min = DshSize.Touch)
            .pressable(onExpand, Radius.md).background(c.hoverSolid)
            .semantics { contentDescription = description }
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        DshTile(CardText.icon(card), tint = if (status == CardText.Status.Done) c.success else c.labelSecondary,
            background = if (status == CardText.Status.Done) c.successTertiary else c.selector)
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, Modifier.weight(1f, fill = false), style = DshType.xs13m, color = c.labelPrimary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (value != null) Text(value, Modifier.weight(1f, fill = false), style = DshType.xs13,
                color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        when (status) {
            CardText.Status.Done -> Tag(stringResource(R.string.card_bar_done), Tone.Success)
            CardText.Status.Warn -> Tag(if (undone) stringResource(R.string.card_undone) else stringResource(R.string.card_msg_failed), Tone.Warn)
            CardText.Status.None -> Unit
        }
        if (turnEnd != null) Text(CardTime.relative(context, (now - turnEnd).coerceAtLeast(0L)),
            style = DshType.xxs12, color = c.labelTertiary, maxLines = 1)
        Chevron(open = false, size = 12.dp, tint = c.labelTertiary)
    }
}

@Composable
fun ResultCard(card: Card, callId: String, undone: Boolean, turnEnd: Long?, modifier: Modifier = Modifier, undo: Boolean = true,
               collapsible: Boolean = false, onCollapse: (() -> Unit)? = null, args: JsonObject? = null) {
    val c = Dsh.colors
    val context = LocalContext.current
    val description = remember(card, undone) { CardText.describe(context, card, undone) }
    var viewer by remember { mutableStateOf(false) }
    var showArgs by rememberSaveable(callId) { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth().widthIn(max = 600.dp)) {
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(c.bgLayer1).border(Hairline, c.borderL2, Radius.lg)
        .padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // The body reads as one description; the actions below stay separate buttons. A list keeps its rows
        // (each can be tapped) and gets the description on top.
        val body = if (card is Card.Items) Modifier.semantics { contentDescription = description } else Modifier.clearAndSetSemantics { contentDescription = description }
        Column(Modifier.fillMaxWidth().then(body), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when (card) {
                is Card.Facts -> FactsCard(card)
                is Card.Items -> ListCard(card)
                is Card.Media -> MediaCard(card, viewer) { viewer = it }
                is Card.File -> FileCard(card)
                is Card.Place -> PlaceCard(card)
                is Card.Event -> EventCard(card)
                is Card.Change -> ChangeCard(card, undone)
                is Card.Message -> MessageCard(card)
                is Card.Link -> LinkCard(card)
                is Card.Screen -> ScreenCard(card)
            }
        }
        if (args != null && args.isNotEmpty()) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(Modifier.fillMaxWidth().pressable({ showArgs = !showArgs }, Radius.sm).padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Chevron(open = showArgs, size = 12.dp, tint = c.labelTertiary)
                    Text(stringResource(R.string.tool_arguments), style = DshType.xs13, color = c.labelSecondary)
                }
                if (showArgs) ToolArguments(args)
            }
        }
        CardActionRow(card, callId, undone, turnEnd, undo) { viewer = true }
    }
    if (collapsible && onCollapse != null) Chevron(open = true, size = 12.dp, tint = c.labelTertiary,
        modifier = Modifier.align(Alignment.TopEnd).padding(8.dp).clip(Radius.sm)
            .pressable(onCollapse, Radius.sm).padding(4.dp))
    }
}

/** The card's title line: an icon and a title, with an optional trailing note. */
@Composable
internal fun CardTitle(@DrawableRes icon: Int, title: String, trailing: String? = null) {
    val c = Dsh.colors
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DIcon(icon, size = 14.dp, tint = c.labelTertiary)
        Text(title, Modifier.weight(1f, fill = false), style = DshType.xs13m, color = c.labelSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing?.let { Text(it, style = DshType.xxs12, color = c.labelTertiary, maxLines = 1) }
    }
}

@Composable
internal fun CardColumn(content: @Composable ColumnScope.() -> Unit) = Column(verticalArrangement = Arrangement.spacedBy(4.dp), content = content)

/**
 * The card's actions (§3), at most three, only those that can work here: a remote conversation's paths are on
 * its computer, 继续问 needs a composer, 撤销 needs the change still on record and the turn's window open.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CardActionRow(card: Card, callId: String, undone: Boolean, turnEnd: Long?, undoAllowed: Boolean, onPlay: () -> Unit) {
    val host = LocalCardHost.current
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    val wantsUndo = CardAction.Undo in card.actions && undoAllowed && host != null && !undone && host.canUndo(callId)
    // The window closes by itself: look again now and then while the button shows.
    if (wantsUndo && turnEnd != null) LaunchedEffect(turnEnd) {
        // One-second ticks only in the final two minutes where mm:ss changes every second.
        while (UndoLedger.window(turnEnd, System.currentTimeMillis()) == UndoLedger.Window.Open) {
            delay(1_000L)
            now = System.currentTimeMillis()
        }
        now = System.currentTimeMillis()
    }
    val window = UndoLedger.window(turnEnd, now)
    val actions = card.actions.filter { a ->
        when (a) {
            is CardAction.Open -> CardActions.opens(a.target, host)
            is CardAction.Share -> a.path == null || host?.remote != true
            is CardAction.Ask -> host?.ask != null
            CardAction.Undo -> wantsUndo
            else -> true
        }
    }
    if (actions.isEmpty()) return
    val actionsLabel = stringResource(R.string.card_actions_label)
    FlowRow(Modifier.semantics { contentDescription = actionsLabel },
        horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        actions.forEach { a ->
            when (a) {
                is CardAction.Open -> Btn(stringResource(R.string.card_open), R.drawable.dsw_right_up_outline) { scope.launch { CardActions.open(context, a.target, host) } }
                is CardAction.Copy -> Btn(stringResource(R.string.copy), R.drawable.dsw_copy_outline) { CardActions.copy(context, a.text) }
                is CardAction.Share -> Btn(stringResource(R.string.share), R.drawable.dsw_share_outline) {
                    scope.launch {
                        val media = card as? Card.Media
                        if (a.path == null && a.text == null && media != null && host != null) mediaSource(context, host.sessionId, media)?.let {
                            io.github.jackwener.dsh.core.designsystem.ImageFiles.share(context, it)
                        } else CardActions.share(context, a.path, a.text)
                    }
                }
                CardAction.Play -> Btn(stringResource(R.string.card_view), R.drawable.dsw_fullscreen_outline, onClick = onPlay)
                is CardAction.Navigate -> Btn(stringResource(R.string.card_navigate), R.drawable.dsw_right_up_outline) { CardActions.navigate(context, a) }
                is CardAction.Ask -> Btn(stringResource(R.string.card_ask), R.drawable.dsw_question_outline) { host?.ask?.invoke(a.prompt) }
                CardAction.Undo -> UndoBtn(window, turnEnd, now, host, callId, context, scope)
            }
        }
    }
}

@Composable
private fun Btn(label: String, @DrawableRes icon: Int, enabled: Boolean = true, onClick: () -> Unit) =
    DButton(label, onClick, variant = BtnVariant.Outline, size = BtnSize.Sm, enabled = enabled, icon = icon)

/** Undo shows the remaining window and its expired state; the action itself stays guarded by the ledger. */
@Composable
private fun UndoBtn(window: UndoLedger.Window, turnEnd: Long?, now: Long, host: CardHost?, callId: String,
                    context: android.content.Context, scope: kotlinx.coroutines.CoroutineScope) {
    val label = when (window) {
        UndoLedger.Window.Running -> stringResource(R.string.card_undo_after_turn)
        UndoLedger.Window.Open -> stringResource(R.string.card_undo_countdown, CardTime.countdown(UndoLedger.remainingMs(turnEnd, now) ?: 0L))
        UndoLedger.Window.Closed -> stringResource(R.string.card_undo_expired_short)
    }
    Btn(label, R.drawable.dsw_refresh_outline, enabled = window == UndoLedger.Window.Open) {
        scope.launch {
            val outcome = host!!.undo(callId)
            CardActions.undoMessage(context, outcome)?.let { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() }
        }
    }
}
