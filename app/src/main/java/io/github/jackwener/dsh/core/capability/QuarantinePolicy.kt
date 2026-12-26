package io.github.jackwener.dsh.core.capability

/**
 * Selective Dual-LLM isolation (Q-27②). The second model is a lossy semantic filter, so it is
 * reserved for free-form external text where no deterministic extractor exists (web pages, opened
 * files). App-produced structured results (screen tree / lists / notes / settings / adb_op) already
 * have a fixed schema and deterministic redaction: rewriting them through a model only drops the
 * details the model needs (titles, authors, counts) and turns one upstream hiccup into a hard
 * fail-closed outage. Images cannot be sanitized by a text model either: they stay untouched and
 * are covered by the same untrusted-content notice as every other result.
 *
 * Pure and JVM-testable.
 */
object QuarantinePolicy {
    /** Off by default; the three opt-in tiers differ only in which untrusted sources use Q-LLM. */
    enum class Mode(val id: String) {
        OFF("off"),
        /** Free-form external documents only (web pages, opened files). */
        LENIENT("lenient"),
        /** Free-form documents plus the highest-exposure free-form app content (SMS). Screen trees stay deterministic. */
        STANDARD("standard"),
        /** Every non-deterministic untrusted result (adds notifications, contacts, calendar, clipboard). */
        STRICT("strict");

        companion object {
            fun of(raw: String?): Mode = entries.firstOrNull { it.id == raw } ?: OFF
        }
    }

    /** App-produced results with a stable deterministic format: no second model call needed. */
    private val DETERMINISTIC = setOf(
        "file_list", "file_stat", "app_list", "app_info", "app_guide", "app_note",
        "location_get", "device_status", "setting_get", "adb_op", "read_untrusted",
        "screen_read", "screen_capture",
        "screen_tap", "screen_swipe", "screen_scroll", "screen_type", "screen_key",
        "screen_back", "screen_home", "screen_wait", "screen_set_wheel", "screen_long_press",
        "modlens_read_image",
    )

    /** Free-form external prose: web pages, opened documents, browser content. */
    private val FREE_PROSE = setOf("web_fetch", "file_read", "browser_open", "browser_click", "browser_screenshot")

    fun shouldIsolate(tool: String, text: String, hasImages: Boolean, mode: Mode = Mode.STANDARD): Boolean {
        if (mode == Mode.OFF || hasImages || text.isBlank()) return false
        if (tool in DETERMINISTIC) return false
        // A text extractor cannot sanitize pixels; the image passes through under the untrusted notice.
        if (hasImages) return false
        return when (mode) {
            Mode.OFF -> false
            Mode.LENIENT -> tool in FREE_PROSE || tool.startsWith("browser_")
            Mode.STANDARD -> tool in FREE_PROSE || tool.startsWith("browser_") || tool == "sms_read"
            Mode.STRICT -> tool in FREE_PROSE || tool.startsWith("browser_") || tool == "sms_read" ||
                tool in setOf("notification_list", "contacts_search", "calendar_read", "call_log_read", "clipboard_get")
        }
    }
}
