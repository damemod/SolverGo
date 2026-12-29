package io.github.jackwener.dsh.feature.conversation.cards

import android.content.Context
import android.text.format.DateUtils
import androidx.annotation.DrawableRes
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.Card

/** Words for cards: when an event is, the one-line summary (floating ball), the accessibility description. */
object CardText {
    @DrawableRes fun icon(card: Card): Int = when (card) {
        is Card.Facts -> R.drawable.dsw_gauge_outline
        is Card.Items -> R.drawable.dsw_flat_list_outline
        is Card.Media -> R.drawable.dsw_fullscreen_outline
        is Card.File -> if (card.mime == "inode/directory") R.drawable.dsw_folder_open_outline else R.drawable.dsw_deliver_doc
        is Card.Place -> R.drawable.dsw_goal_outline
        is Card.Event -> if (card.at != null && card.location == null && card.time?.length == 5) R.drawable.dsw_alarm_clock_outline else R.drawable.dsw_clock_outline
        is Card.Change -> R.drawable.dsw_sliders_two_outline
        is Card.Message -> R.drawable.dsw_paper_plane_outline
        is Card.Link -> R.drawable.dsw_globe_outline
        is Card.Screen -> R.drawable.dsw_user_outline
    }

    /** Title row of the folded one-line bar; every card kind starts folded (docs/RESULT-CARDS.md). */
    fun barTitle(context: Context, card: Card): String = when (card) {
        is Card.Change -> card.item
        is Card.Event -> card.title
        is Card.Facts -> card.title
        is Card.Message -> context.getString(R.string.card_message_to, card.to)
        is Card.File -> card.name
        is Card.Items -> card.title
        is Card.Media -> card.caption ?: context.getString(R.string.card_kind_media)
        is Card.Place -> card.name ?: card.address ?: "%.5f, %.5f".format(card.lat, card.lng)
        is Card.Link -> card.title ?: card.domain
        is Card.Screen -> card.app ?: card.did
    }

    /** Compact primary value shown on the folded bar (e.g. "关 → 开"). */
    fun barValue(context: Context, card: Card): String? = when (card) {
        is Card.Change -> listOfNotNull(card.from, card.to).joinToString(" → ")
        is Card.Event -> card.time ?: whenOf(context, card)
        is Card.Facts -> card.emphasis
        is Card.Message -> card.text
        is Card.File -> card.detail ?: card.size?.let { size(context, it) }
        is Card.Items -> context.getString(R.string.card_items_n, card.total)
        is Card.Media -> null
        is Card.Place -> card.address.takeIf { card.name != null }
        is Card.Link -> card.domain.takeIf { card.title != null }
        is Card.Screen -> card.did.takeIf { card.app != null }
    }

    /** Small status tag on the folded bar; null when neutral. */
    fun barStatus(card: Card, undone: Boolean): Status = when {
        undone || (card is Card.Message && card.status == "failed") -> Status.Warn
        card is Card.Change || card is Card.Event || card is Card.Message -> Status.Done
        else -> Status.None
    }

    enum class Status { None, Done, Warn }

    fun whenOf(context: Context, e: Card.Event): String? = listOfNotNull(
        e.at?.let { DateUtils.formatDateTime(context, it, DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_ALL) },
        e.time?.takeIf { e.at == null || it.length > 5 },
    ).joinToString(" · ").ifEmpty { null }

    fun size(context: Context, bytes: Long): String = android.text.format.Formatter.formatShortFileSize(context, bytes)

    /** One line for the floating ball's capsule when a task ends (§4): 已设 07:30 闹钟. */
    fun summary(context: Context, card: Card): String = when (card) {
        is Card.Event -> context.getString(R.string.card_sum_event, card.title, card.time ?: card.at?.let { whenOf(context, card) } ?: "").trim()
        is Card.Change -> context.getString(R.string.card_sum_change, card.item, card.to)
        is Card.File -> context.getString(if (card.created) R.string.card_sum_file_new else R.string.card_sum_file, card.name)
        is Card.Message -> context.getString(if (card.status == "failed") R.string.card_sum_message_failed else R.string.card_sum_message, card.to)
        is Card.Media -> context.getString(R.string.card_sum_media)
        is Card.Place -> card.address ?: card.name ?: "%.5f, %.5f".format(card.lat, card.lng)
        is Card.Facts -> card.emphasis?.let { "${card.title} $it" } ?: card.title
        is Card.Items -> "${card.title} · ${card.total}"
        is Card.Link -> card.title ?: card.domain
        is Card.Screen -> card.did
    }

    /** What TalkBack reads for a card: its type, then everything it shows. */
    fun describe(context: Context, card: Card, undone: Boolean): String {
        val kind = context.getString(when (card) {
            is Card.Facts -> R.string.card_kind_facts; is Card.Items -> R.string.card_kind_list; is Card.Media -> R.string.card_kind_media
            is Card.File -> R.string.card_kind_file; is Card.Place -> R.string.card_kind_place; is Card.Event -> R.string.card_kind_event
            is Card.Change -> R.string.card_kind_change; is Card.Message -> R.string.card_kind_message; is Card.Link -> R.string.card_kind_link
            is Card.Screen -> R.string.card_kind_screen
        })
        val body = when (card) {
            is Card.Facts -> listOf(card.title) + listOfNotNull(card.emphasis) + card.rows.map { "${it.label}: ${it.value}" }
            is Card.Items -> listOf(card.title, context.getString(R.string.card_items_n, card.total)) +
                card.items.map { listOfNotNull(it.title, it.subtitle).joinToString(", ") }
            is Card.Media -> listOfNotNull(card.caption)
            is Card.File -> listOfNotNull(card.name, card.size?.let { size(context, it) }, card.detail, card.path)
            is Card.Place -> listOfNotNull(card.name, card.address, card.accuracyM?.let { context.getString(R.string.card_accuracy, it) })
            is Card.Event -> listOfNotNull(card.title, whenOf(context, card), card.repeat, card.location)
            is Card.Change -> listOf(card.item, context.getString(R.string.card_change_desc, card.from ?: "—", card.to)) +
                listOfNotNull(if (undone) context.getString(R.string.card_undone) else null)
            is Card.Message -> listOf(context.getString(R.string.card_message_desc, card.channel, card.to), card.text, status(context, card.status))
            is Card.Link -> listOfNotNull(card.title, card.domain, card.summary)
            is Card.Screen -> listOfNotNull(card.app, card.did)
        }
        return (listOf(kind) + body).joinToString("; ")
    }

    fun status(context: Context, status: String): String = context.getString(when (status) {
        "failed" -> R.string.card_msg_failed; "draft" -> R.string.card_msg_draft; "shared" -> R.string.card_msg_shared; else -> R.string.card_msg_sent
    })
}
