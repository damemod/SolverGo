package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap

/**
 * P1′-SEC T1-2: binds the exact arguments an approval card showed to the (session, call) that may
 * execute, so a call whose parameters drifted between the card and the invoke is refused.
 *
 * Extracted from SessionStore's private helpers so the security logic is plain JVM-testable
 * (no Android API), matching the project rule "pure security logic lives in a tested unit".
 * Behaviour is byte-for-byte equivalent to the original inline implementation:
 *  - [canonical] is a structure-normalised string (object keys sorted, order-insensitive);
 *  - [record] stores a canonical form; blank/unparseable args bind to "{}" (fail closed);
 *  - [verify] consumes the record once and compares; a missing record returns true because
 *    engine-auto-allowed and rule-step calls carry no app-side approval record by design;
 *  - [discard] drops a record on rejection.
 */
class ApprovalArgsBinding {
    private val approved = ConcurrentHashMap<String, String>()

    private fun key(sessionId: String, callId: String) = "$sessionId\u0000$callId"

    /** Structure-normalised representation: object keys sorted recursively, arrays keep order. */
    fun canonical(e: JsonElement): String = when (e) {
        is JsonObject -> "{" + e.entries.sortedBy { it.key }
            .joinToString(",") { "\"${it.key}\":" + canonical(it.value) } + "}"
        is JsonArray -> "[" + e.joinToString(",") { canonical(it) } + "]"
        else -> e.toString()
    }

    /** Record the args the user approved for (session, call). Blank/unparseable binds to "{}". */
    fun record(sessionId: String, callId: String, args: String?) {
        val c = if (args.isNullOrBlank()) "{}"
            else runCatching { canonical(RpcJson.parseToJsonElement(args)) }.getOrDefault("{}")
        approved[key(sessionId, callId)] = c
    }

    /**
     * Consume the record once and report whether [args] structurally equal what was approved.
     * A missing record returns true: that call was not gated by an app-side card (engine auto-allow
     * or rule step), a path the original inline implementation deliberately allowed through.
     */
    fun verify(sessionId: String, callId: String, args: JsonObject): Boolean {
        val approvedForm = approved.remove(key(sessionId, callId)) ?: return true
        return canonical(args) == approvedForm
    }

    /** Drop a pending record when the user rejected the card. */
    fun discard(sessionId: String, callId: String) { approved.remove(key(sessionId, callId)) }
}
