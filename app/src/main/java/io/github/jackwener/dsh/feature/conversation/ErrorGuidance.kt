package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.R

/**
 * Cheap, honest next-step hints for known failure classes. Null means "no known remediation" —
 * the raw error is still shown verbatim, never replaced by a guess.
 */
object ErrorGuidance {
    fun hintOf(error: String?): Int? {
        val e = error?.lowercase() ?: return null
        return when {
            "coordinate_rate_limit" in e || "rate_limit" in e -> R.string.err_hint_rate
            "securityexception" in e || "permission denied" in e || "missing permission" in e -> R.string.err_hint_permission
            "saf" in e || "document_file" in e || "bad uri" in e -> R.string.err_hint_saf
            "timed out" in e || "timeout" in e || "etimedout" in e -> R.string.err_hint_timeout
            "enotfound" in e || "econnrefused" in e || "network" in e -> R.string.err_hint_network
            "finality" in e || "outward" in e || "denied" in e || "rejected" in e -> R.string.err_hint_denied
            "session-fork" in e || "session_fork" in e || "content_mismatch" in e -> R.string.err_hint_fork
            else -> null
        }
    }
}
