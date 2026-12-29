package io.github.jackwener.dsh.feature.conversation.cards

import android.content.Context
import io.github.jackwener.dsh.R
import java.util.Locale

/** Relative time and countdown labels for result cards, with pure bucket logic for tests. */
internal object CardTime {
    enum class Bucket { JustNow, Minutes, Hours, Days }

    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val DAY = 24 * HOUR

    fun bucket(elapsedMs: Long): Bucket = when {
        elapsedMs < MINUTE -> Bucket.JustNow
        elapsedMs < HOUR -> Bucket.Minutes
        elapsedMs < DAY -> Bucket.Hours
        else -> Bucket.Days
    }

    fun unitCount(elapsedMs: Long): Long = when (bucket(elapsedMs)) {
        Bucket.JustNow -> 0L
        Bucket.Minutes -> elapsedMs / MINUTE
        Bucket.Hours -> elapsedMs / HOUR
        Bucket.Days -> elapsedMs / DAY
    }

    fun relative(context: Context, elapsedMs: Long): String = when (bucket(elapsedMs)) {
        Bucket.JustNow -> context.getString(R.string.card_relative_just_now)
        Bucket.Minutes -> context.resources.getQuantityString(R.plurals.card_relative_minutes, unitCount(elapsedMs).toInt(), unitCount(elapsedMs))
        Bucket.Hours -> context.resources.getQuantityString(R.plurals.card_relative_hours, unitCount(elapsedMs).toInt(), unitCount(elapsedMs))
        Bucket.Days -> context.resources.getQuantityString(R.plurals.card_relative_days, unitCount(elapsedMs).toInt(), unitCount(elapsedMs))
    }

    /** Remaining undo window as mm:ss, always with ASCII digits. */
    fun countdown(remainingMs: Long): String {
        val seconds = (remainingMs / 1000).coerceAtLeast(0L)
        return String.format(Locale.US, "%02d:%02d", seconds / 60, seconds % 60)
    }
}
