package io.github.jackwener.dsh.feature.conversation.cards

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.Card
import io.github.jackwener.dsh.core.capability.CardAction
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshSize
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.pressable
import kotlinx.coroutines.launch

/** Lists show their first rows; 展开 shows the rest of what was kept, and the total says how many there are in all. */
private const val FOLDED_ROWS = 5
private const val SEARCH_THRESHOLD = 8

/** Search appears only for lists long enough to need it. */
internal fun showListSearch(itemCount: Int) = itemCount > SEARCH_THRESHOLD

/** Case-insensitive match on both the title and the subtitle. */
internal fun filterListItems(items: List<Card.Item>, query: String): List<Card.Item> {
    val q = query.trim().lowercase()
    if (q.isEmpty()) return items
    return items.filter { it.title.lowercase().contains(q) || it.subtitle?.lowercase()?.contains(q) == true }
}

/** List: title and count, rows of title + subtitle; a row with an action (dial, open the file, the page) is tappable. */
@Composable
internal fun ListCard(card: Card.Items) {
    val c = Dsh.colors
    val context = LocalContext.current
    val host = LocalCardHost.current
    val scope = rememberCoroutineScope()
    var all by rememberSaveable(card) { mutableStateOf(false) }
    var query by rememberSaveable(card) { mutableStateOf("") }
    val matching: List<Card.Item> = remember(card, query) { filterListItems(card.items, query) }
    // Search results use the same bounded fold so a broad query cannot inflate a non-virtualized Column.
    val rows: List<Card.Item> = if (all) matching else matching.take(FOLDED_ROWS)
    CardColumn {
        CardTitle(R.drawable.dsw_flat_list_outline, card.title,
            if (rows.size != card.total || query.isNotEmpty()) stringResource(R.string.card_items_shown, rows.size, card.total)
            else stringResource(R.string.card_items_n, card.total))
        if (showListSearch(card.items.size)) DInput(query, { query = it }, placeholder = stringResource(R.string.card_list_search))
        for (item in rows) {
            val open = (item.action as? CardAction.Open)?.takeIf { CardActions.opens(it.target, host) }
            val copy = item.action as? CardAction.Copy
            val click: (() -> Unit)? = when {
                open != null -> ({ scope.launch { CardActions.open(context, open.target, host) } })
                copy != null -> ({ CardActions.copy(context, copy.text) })
                else -> null
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(vertical = 3.dp).then(
                    if (click != null) Modifier.pressable(click, Radius.sm) else Modifier)) {
                    Text(item.title, style = DshType.xs13, color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    item.subtitle?.takeIf { it.isNotBlank() }?.let { Text(it, style = DshType.xxs12, color = c.labelTertiary, maxLines = 2, overflow = TextOverflow.Ellipsis) }
                }
                if (click != null) {
                    Spacer(Modifier.width(4.dp))
                    IconBtn(if (open != null) R.drawable.dsw_right_up_outline else R.drawable.dsw_copy_outline,
                        click, contentDescription = "${stringResource(if (open != null) R.string.card_open else R.string.copy)}: ${item.title}",
                        size = DshSize.Touch, iconSize = 18.dp,
                        tint = c.link, shape = Radius.sm)
                }
            }
        }
        if (query.isNotEmpty() && rows.isEmpty()) Text(stringResource(R.string.card_list_no_match),
            style = DshType.xxs12, color = c.labelSecondary)
        val hidden = matching.size - rows.size
        val beyond = card.total - card.items.size
        if (hidden > 0) Text(stringResource(R.string.card_show_all, hidden),
            Modifier.fillMaxWidth().heightIn(min = DshSize.Touch).pressable({ all = true }, Radius.sm).padding(horizontal = 2.dp),
            style = DshType.xs13, color = c.link, maxLines = 1)
        else if (beyond > 0) Text(stringResource(R.string.card_more_n, beyond), style = DshType.xxs12, color = c.labelTertiary)
    }
}
