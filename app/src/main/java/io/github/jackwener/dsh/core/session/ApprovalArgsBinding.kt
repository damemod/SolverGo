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
 *
 * Replay hardening (2026-12-13): a consumed/rejected key is remembered in [settled]. Without it,
 * [verify] treated "record already removed" as "never approved", so an engine that re-submitted a
 * rejected call with the same id after the card was consumed passed automatically. States per key:
 *  - no record and not settled -> engine auto-allowed / rule step, passes (by design);
 *  - a live record -> compared once, then removed and marked settled;
 *  - pending bind (args unavailable on the card) -> first execution binds and passes, later replays refused;
 *  - settled (consumed or rejected) -> replay, refused.
 */
class ApprovalArgsBinding {
    private val approved = ConcurrentHashMap<String, String>()
    /**
     * Approved calls whose arguments were NOT available when the card was shown. The engine's
     * `approval/request` carries no args and the `tool/call` event is emitted AFTER pre-execute,
     * so `callArguments()` cannot find them yet: record() receives null. Such a call cannot be
     * compared against what the user saw (nothing was shown), so we bind on the first verify
     * instead — fail-closed on replay and on any later drift, but the first real execution passes.
     */
    private val pendingBind = ConcurrentHashMap.newKeySet<String>()
    /** Keys whose approval was already consumed or rejected: a second verify is a replay. */
    private val settled = ConcurrentHashMap.newKeySet<String>()
    /**
     * Same-instance mutual exclusion: verify removes the record and marks the key settled in one
     * critical section. Without it, a concurrent record() could re-arm the key between remove and
     * settled.add, and a concurrent verify() could observe the half-transitioned state. All three
     * operations synchronize on this lock so no caller sees the intermediate state.
     */
    private val lock = Any()

    private fun key(sessionId: String, callId: String) = "$sessionId\u0000$callId"

    /** Structure-normalised representation: object keys sorted recursively, arrays keep order. */
    fun canonical(e: JsonElement): String = when (e) {
        is JsonObject -> "{" + e.entries.sortedBy { it.key }
            .joinToString(",") { "\"${it.key}\":" + canonical(it.value) } + "}"
        is JsonArray -> "[" + e.joinToString(",") { canonical(it) } + "]"
        else -> e.toString()
    }

    /** Record the args the user approved for (session, call). If unavailable, bind on first verify. */
    fun record(sessionId: String, callId: String, args: String?) = synchronized(lock) {
        val k = key(sessionId, callId)
        settled.remove(k) // a fresh approval for the same key re-arms it (new card, new call id in practice)
        if (args.isNullOrBlank()) {
            // No args at approval time (the common case: engine sends no args + tool/call event
            // is emitted after pre-execute). Bind on the first verify instead of pinning "{}"
            // — otherwise EVERY approved shell call would mismatch its real arguments.
            approved.remove(k)
            pendingBind.add(k)
            return@synchronized
        }
        val c = runCatching { canonical(RpcJson.parseToJsonElement(args)) }.getOrDefault("{}")
        pendingBind.remove(k)
        approved[k] = c
    }

    /**
     * Consume the record once and report whether [args] structurally equal what was approved.
     * Returns false for a replay of an already consumed/rejected key; true only for a call that was
     * never gated by an app-side card (engine auto-allow or rule step).
     */
    fun verify(sessionId: String, callId: String, args: JsonObject): Boolean = synchronized(lock) {
        val k = key(sessionId, callId)
        // Replay of a consumed/rejected approval is always refused, whichever binding path it used.
        if (settled.contains(k)) return false
        if (pendingBind.remove(k)) {
            // The approval card had no args to show, so there is nothing to compare against at this
            // first execution. Bind to the real args NOW and consume: the same call cannot be
            // replayed with different parameters later (fail-closed), but the legitimate first
            // run — the one the user just approved — is allowed through.
            settled.add(k)
            return true
        }
        val approvedForm = approved.remove(k)
        if (approvedForm == null) return true // never gated by an app-side card (engine auto-allow / rule step)
        settled.add(k) // consume + mark settled atomically under lock
        canonical(args) == approvedForm
    }

    /** Drop a pending record when the user rejected the card, and mark the key settled. */
    fun discard(sessionId: String, callId: String) = synchronized(lock) {
        val k = key(sessionId, callId)
        approved.remove(k)
        pendingBind.remove(k)
        settled.add(k)
    }
}
