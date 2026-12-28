package io.github.jackwener.dsh.core.session

import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Task-scoped approval: what one "allow this kind of operation for this task" choice covers.
 *
 * A card can offer one rung between a per-call card and "always allow" (one scope, 30 minutes):
 * the anchor scope plus the sibling tools that write into the same folder. The bundle is derived
 * only from the call's own arguments through [ScopeKey.derive]'s scope — the same derivation that
 * feeds every other grant — never from a model-supplied plan, a skill or a note: nothing an
 * untrusted text says can widen what a card promises.
 *
 * Invariants:
 *  - [bundle] never invents a resource: every member carries the anchor's resource string;
 *  - a member enters only when [eligible] accepts its tool (no dangerous, once-only, free-form
 *    shell or per-call-confirmed tools);
 *  - `file_move` is deliberately not a sibling: its source side can be anywhere, so "write in this
 *    folder" must not authorize moving arbitrary files into it;
 *  - the resource string lives in memory only; the append-only ledger records [digestOf] instead.
 */
object IntentScopes {
    /** Tools whose scope resource is the folder they write into. */
    val WRITE_FAMILY: List<String> = listOf("file_write", "file_mkdir", "archive_create", "archive_extract")

    /** Scopes one task-scoped grant answered on a card for [anchor] covers (anchor first). */
    fun bundle(anchor: ScopeKey, eligible: (String) -> Boolean): List<ScopeKey> {
        val candidates = if (anchor.tool in WRITE_FAMILY && anchor.resource.endsWith("/**")) {
            WRITE_FAMILY.map { ScopeKey(it, anchor.resource) }
        } else listOf(anchor)
        return candidates.filter { it == anchor || eligible(it.tool) }.distinct()
    }

    /** Identifies a bundle in the ledger without writing the resource path: SHA-256 over sorted scopes. */
    fun digestOf(scopes: List<ScopeKey>): String =
        MessageDigest.getInstance("SHA-256")
            .digest(scopes.map { it.tool + "|" + it.resource }.sorted().joinToString("\n").toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}

/**
 * Task-scoped grants (memory only, thread-safe). One grant is a bundle answered on one card and
 * dies as a whole: when the turn ends ([SessionStore.onTurnFinished]), when its TTL expires, or
 * when revoked. Matching mirrors [ScopeGrants.allows]: exact scope, same-tool [ScopeKey.ANY], and a
 * granted folder covering deeper folders.
 */
class IntentGrants(
    private val ttlMs: Long = TTL_MS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    data class Grant(
        val id: String,
        val sessionId: String,
        val scopes: List<ScopeKey>,
        val grantedAt: Long,
        val expiresAt: Long,
    ) {
        fun expired(at: Long): Boolean = at >= expiresAt
        val digest: String get() = IntentScopes.digestOf(scopes)
    }

    private val grants = ConcurrentHashMap<String, ConcurrentHashMap<String, Grant>>()

    fun grant(sessionId: String, scopes: List<ScopeKey>): Grant {
        val at = now()
        val g = Grant(UUID.randomUUID().toString(), sessionId, scopes, at, at + ttlMs)
        grants.computeIfAbsent(sessionId) { ConcurrentHashMap() }[g.id] = g
        return g
    }

    fun allows(sessionId: String, scope: ScopeKey): Grant? {
        val m = grants[sessionId] ?: return null
        val at = now()
        m.entries.removeIf { it.value.expired(at) }
        return m.values.firstOrNull { g -> g.scopes.any { matches(it, scope) } }
    }

    fun revoke(sessionId: String, id: String): Boolean = grants[sessionId]?.remove(id) != null

    fun revokeSession(sessionId: String): Int = grants.remove(sessionId)?.size ?: 0

    /** Drops every grant holding a scope under a revoked SAF root (across all sessions). */
    fun revokeUnder(rootPath: String): Int {
        var removed = 0
        for (m in grants.values) {
            val iterator = m.values.iterator()
            while (iterator.hasNext()) {
                val grant = iterator.next()
                if (grant.scopes.any { ScopeGrants.isUnder(it.resource, rootPath) }) {
                    iterator.remove()
                    removed++
                }
            }
        }
        return removed
    }

    fun active(sessionId: String): List<Grant> {
        val m = grants[sessionId] ?: return emptyList()
        val at = now()
        m.entries.removeIf { it.value.expired(at) }
        return m.values.sortedBy { it.grantedAt }
    }

    fun size(): Int = grants.values.sumOf { it.size }

    companion object {
        const val TTL_MS: Long = ScopeGrants.DEFAULT_TTL_MS

        /** One granted scope covering one asked scope; the same three rules as [ScopeGrants.allows]. */
        fun matches(granted: ScopeKey, asked: ScopeKey): Boolean =
            granted.tool == asked.tool && (
                granted == asked || granted.resource == ScopeKey.ANY ||
                    (granted.resource.endsWith("/**") &&
                        ScopeGrants.isUnder(asked.resource, granted.resource.removeSuffix("/**")))
                )
    }
}
