package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.RowStatus

/**
 * The current conversation's subagent states, keyed by the child id below [sessionId].
 * `SessionStore.status` covers every visible session, so a plain contains('/') check would mix
 * in other conversations' subagents; the slash boundary also keeps a sibling id like "ab" from
 * matching a root named "a".
 */
internal fun subagentStatusFor(sessionId: String, all: Map<String, RowStatus>): Map<String, RowStatus> {
    if (sessionId.isEmpty()) return emptyMap()
    val prefix = "$sessionId/"
    return all.entries
        .filter { it.key.startsWith(prefix) }
        .sortedBy { it.key }
        .associate { it.key.removePrefix(prefix) to it.value }
}
