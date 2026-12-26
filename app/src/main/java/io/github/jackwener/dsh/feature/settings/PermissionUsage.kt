package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.core.session.AuditEntry

/** Deterministic mapping from granted OS permissions to the tool families that depend on them. */
object PermissionUsage {
    fun covers(permissionId: String, tool: String): Boolean = when (permissionId) {
        "accessibility" -> tool.startsWith("screen_") || tool == "adb_op"
        "notif_access" -> tool.startsWith("notification_")
        "comms" -> tool.startsWith("contacts_") || tool.startsWith("sms_") ||
            tool.startsWith("call_") || tool.startsWith("calendar_")
        "location", "bg_location" -> tool.startsWith("location_")
        "write_settings" -> tool.startsWith("setting_")
        "termux" -> tool == "termux_run"
        // Other permissions (notifications, battery, overlay, alarms, dnd, bluetooth) are
        // infrastructure rather than a directly attributable tool family.
        else -> false
    }

    /** Latest recorded audit time for a permission; null when no attributable tool ran. */
    fun lastUsed(entries: List<AuditEntry>, permissionId: String): Long? =
        entries.filter { covers(permissionId, it.tool) }.maxOfOrNull { it.time }

    /** Coarse age bucket for display; null means "no recorded use". */
    fun age(now: Long, time: Long?): Pair<Long, String>? {
        if (time == null) return null
        val delta = (now - time).coerceAtLeast(0L)
        return when {
            delta < 60_000L -> 0L to "now"
            delta < 3_600_000L -> delta / 60_000L to "min"
            delta < 86_400_000L -> delta / 3_600_000L to "hour"
            else -> delta / 86_400_000L to "day"
        }
    }
}
