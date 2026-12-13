package io.github.jackwener.dsh.core.capability.tools

import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * SAF-style two-stage deletion confirmation tokens.
 *
 * Two facts drive this design (verified 2026-12-12, see
 * docs/02-安全审计与扫描/SAF两段式删除移植方案-A落点-20261212.md):
 *  1. [CallContext] is constructed fresh for every capability/invoke, so a token cannot live there;
 *     it is held by the @Singleton FileTools instance, which survives across calls.
 *  2. D's PENDING_DELETES binds a one-shot token to (session, exact paths, file identity) and
 *     removes the token before the delete runs (consume-once), with a 60s window.
 *
 * This class is plain Kotlin (no Android API) so it can be unit-tested on the JVM.
 */
class DeleteConfirmation(private val ttlMs: Long = DEFAULT_TTL_MS) {

    /**
     * A snapshot of a target taken at probe time, to detect a swap before confirm.
     * [dir] is part of the identity: a file replaced by a same-path folder (or the reverse) must be
     * refused, otherwise confirm would recursively delete a folder the user never saw in the list.
     * Default false keeps older callers/tests source-compatible.
     */
    data class Identity(val size: Long, val modified: Long, val dir: Boolean = false)

    data class Entry(
        val token: String,
        val sessionId: String,
        val paths: List<String>,
        val identity: Map<String, Identity>,
        val issuedAt: Long,
    )

    private val pending = ConcurrentHashMap<String, Entry>()

    /** Issue a one-shot token bound to [sessionId], the exact canonical [paths] and their identity. */
    fun issue(
        sessionId: String,
        paths: List<String>,
        identity: Map<String, Identity>,
        now: Long = System.currentTimeMillis(),
    ): String {
        purge(now)
        val token = UUID.randomUUID().toString()
        pending[token] = Entry(token, sessionId, paths.toList(), identity.toMap(), now)
        return token
    }

    /**
     * Consume-once: the token is removed atomically before any validation, so a wrong-session or
     * expired attempt also burns it (fail-closed, no replay). Returns null when absent/expired/
     * bound to another session.
     */
    fun consume(token: String, sessionId: String, now: Long = System.currentTimeMillis()): Entry? {
        val entry = pending.remove(token) ?: return null
        if (entry.sessionId != sessionId || now - entry.issuedAt > ttlMs || now < entry.issuedAt) return null
        return entry
    }

    /** Drop expired tokens. Uses an iterator (ConcurrentHashMap.removeIf is API 24+). */
    fun purge(now: Long = System.currentTimeMillis()) {
        val it = pending.entries.iterator()
        while (it.hasNext()) {
            val age = now - it.next().value.issuedAt
            if (age > ttlMs || age < 0) it.remove()
        }
    }

    /** Number of live tokens; exposed for tests and diagnostics only. */
    fun pendingCount(): Int = pending.size

    companion object {
        const val DEFAULT_TTL_MS = 60_000L

        /**
         * Collapse overlapping canonical target paths to the outermost ones, preserving input order.
         * A path P covers Q when Q == P or Q starts with "P/" (a path-boundary suffix, so /a does
         * NOT cover /ab). Only outermost paths are actually deleted (deleteRecursively on a parent
         * removes its children), so both probe and confirm must reduce to the SAME set: otherwise
         * deleting a child first changes its parent's mtime and the parent's identity check fails
         * even when nothing changed externally. Pure function, no Android API, JVM-testable.
         */
        fun collapseOverlaps(paths: List<String>): List<String> {
            val unique = paths.distinct()
            val sorted = unique.sortedBy { it.length } // shallower (ancestor) first
            val kept = mutableListOf<String>()
            for (p in sorted) {
                // Skip p if an already-kept shorter path is an ancestor (or the same path).
                if (kept.any { p == it || p.startsWith(it + "/") }) continue
                kept.add(p)
            }
            val keptSet = kept.toSet()
            return unique.filter { it in keptSet } // restore original order
        }
    }
}
