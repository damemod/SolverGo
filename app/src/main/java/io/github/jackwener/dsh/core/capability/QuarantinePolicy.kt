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
    /** App-produced results with a stable schema / deterministic formatting: pass through as-is. */
    private val STRUCTURED_RESULTS = setOf(
        "file_list", "file_stat", "app_list", "app_info", "app_guide", "app_note",
        "calendar_read", "call_log_read", "location_get", "notification_list",
        "contacts_search", "sms_read", "clipboard_get", "device_status", "setting_get", "adb_op",
        "screen_read", "screen_tap", "screen_swipe", "screen_scroll", "screen_type",
        "screen_key", "screen_back", "screen_home", "screen_wait", "screen_set_wheel", "screen_long_press",
        "modlens_read_image",
    )

    fun shouldIsolate(tool: String, text: String, hasImages: Boolean): Boolean {
        // A text sanitizer has nothing to sanitize in an image-bearing result; hiding the image
        // breaks the vision channel, so let the untrusted notice cover it.
        if (hasImages) return false
        if (text.isBlank()) return false
        if (tool in STRUCTURED_RESULTS || tool.startsWith("screen_")) return false
        return true
    }
}
