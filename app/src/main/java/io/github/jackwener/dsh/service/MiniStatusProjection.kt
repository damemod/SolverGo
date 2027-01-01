package io.github.jackwener.dsh.service

import java.util.Locale

/**
 * The one bit of projection the compact window and the capsule share: the turn's ticking duration,
 * formatted mm:ss and capped so a status line never wraps. No new events or persistence.
 */
internal object MiniStatusProjection {
    /** mm:ss from the turn's own start, capped at 60:00+ so a status line never wraps. */
    fun elapsed(startedAt: Long?, now: Long = System.currentTimeMillis()): String? {
        if (startedAt == null) return null
        val sec = ((now - startedAt) / 1000).coerceAtLeast(0)
        return if (sec >= 3600) "60:00+" else String.format(Locale.US, "%d:%02d", sec / 60, sec % 60)
    }
}
