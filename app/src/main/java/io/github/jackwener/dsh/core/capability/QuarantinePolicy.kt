package io.github.jackwener.dsh.core.capability

/**
 * Selective Dual-LLM isolation (Q-27②): keep the model call for content that can carry arbitrary
 * external prose/instructions, but skip it for small structured local metadata where a second model
 * call only adds latency and loses fidelity. The original result still carries the untrusted notice.
 * Pure and JVM-testable.
 */
object QuarantinePolicy {
    /** Local structured reads: bounded rows of names/ids/times, not free-form external prose. */
    private val STRUCTURED_LOCAL = setOf(
        "file_list", "file_stat", "app_list", "calendar_read", "call_log_read", "location_get",
    )
    private const val FAST_MAX_CHARS = 4_000

    fun shouldIsolate(tool: String, text: String, hasImages: Boolean): Boolean {
        if (text.isBlank() && !hasImages) return false
        // Images are untrusted results too: an image-bearing call must always be isolated.
        if (!hasImages && tool in STRUCTURED_LOCAL && text.length <= FAST_MAX_CHARS) return false
        return true
    }
}
