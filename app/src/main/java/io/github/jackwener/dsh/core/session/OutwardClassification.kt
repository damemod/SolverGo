package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Deterministic outward-egress classification for approval (C2). Only facts provable from the
 * tool name and argument values are used here; free-form screen/DOM semantics are not guessed.
 * Shared-storage writes are classified separately by [io.github.jackwener.dsh.core.capability.tools.SharedStorageEgress].
 * Pure and JVM-testable.
 */
object OutwardClassification {
    /** Tools whose every call sends data off-device or to another app/user. */
    private val ALWAYS_OUTWARD = setOf(
        "sms_send", "notification_reply", "share_to_app", "clipboard_set", "notification_open",
        // Free-form shell channels can upload local files (curl --data-binary, …); kept strict by
        // design until a read-only classifier with an equivalent guarantee exists at the app boundary.
        "adb_shell", "termux_run",
    )

    private val SEND_ACTIONS = setOf(
        "android.intent.action.SEND", "android.intent.action.SENDTO",
        "android.intent.action.SEND_MULTIPLE", "android.intent.action.CALL", "android.intent.action.DIAL",
    )
    private val SEND_SCHEMES = listOf("mailto:", "sms:", "smsto:", "mms:", "tel:")

    /** True when the tool is outward for every call (name alone proves egress). */
    fun alwaysOutward(tool: String): Boolean = tool in ALWAYS_OUTWARD

    fun isOutward(tool: String, argsJson: String?): Boolean {
        if (tool in ALWAYS_OUTWARD) return true
        val obj = argsJson?.let { runCatching { RpcJson.parseToJsonElement(it) as? JsonObject }.getOrNull() } ?: return false
        fun str(k: String) = (obj[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        return when (tool) {
            "browser_type", "screen_type" -> str("submit")?.equals("true", ignoreCase = true) == true
            "app_send_intent" -> {
                val action = str("action")?.trim().orEmpty()
                val data = str("data")?.trim()?.lowercase().orEmpty()
                action in SEND_ACTIONS || action.endsWith(".SEND") || action.endsWith(".SENDTO") ||
                    SEND_SCHEMES.any { data.startsWith(it) }
            }
            else -> false
        }
    }
}
