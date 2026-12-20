package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A1: drawer search must match message bodies, not just session titles, and tapping a hit jumps to
 * the matching turn. Guard the source facts: the DAO extracts only text blocks via SQLite JSON1 and
 * keeps the hit seq/snippet, the store escapes LIKE wildcards, the VM debounces and survives DB
 * errors, the drawer shows the snippet and forwards the seq, and ChatStream resolves the seq to a
 * turn and stops tail following.
 */
class SessionSearchTest {
    private val dao = File("src/main/java/io/github/jackwener/dsh/core/data/Database.kt").readText()
    private val store = File("src/main/java/io/github/jackwener/dsh/core/session/SessionStore.kt").readText()
    private val vm = File("src/main/java/io/github/jackwener/dsh/feature/conversation/ConversationViewModel.kt").readText()
    private val drawer = File("src/main/java/io/github/jackwener/dsh/feature/conversation/SessionDrawer.kt").readText()

    @Test fun `DAO extracts only text blocks via JSON1 without schema change`() {
        assertTrue("DAO must use json_each over content", "json_each(json_extract(e.json, '\$.content'))" in dao)
        assertTrue("DAO must use the assistant message path", "json_each(json_extract(e.json, '\$.message.content'))" in dao)
        assertTrue("DAO must restrict to text blocks", "json_extract(je.value, '\$.type') = 'text'" in dao)
        assertTrue("DAO must match the text value", "json_extract(je.value, '\$.text') LIKE :pattern" in dao)
        assertTrue("DAO must escape LIKE wildcards", "ESCAPE '\\'" in dao)
        assertTrue("DAO must expose search()", "suspend fun search(pattern: String): List<SearchHit>" in dao)
        assertTrue("DAO must return the matching seq and snippet", "AS snippet" in dao)
        assertTrue("SearchHit carries sessionId, seq and snippet", "data class SearchHit" in dao)
    }

    @Test fun `store escapes LIKE wildcards before search`() {
        assertTrue("SessionStore must expose search", "suspend fun search(q: String): List<SearchHit>" in store)
        assertTrue("store must escape backslash", "q.replace(\"\\\\\", \"\\\\\\\\\")" in store)
        assertTrue("store must escape percent", "replace(\"%\", \"\\\\%\")" in store)
        assertTrue("store must escape underscore", "replace(\"_\", \"\\\\_\")" in store)
        assertTrue("store must wrap with percent", "dao.search(\"%\$escaped%\")" in store)
    }

    @Test fun `view model debounces and survives search errors`() {
        assertTrue("HomeViewModel must debounce queries", ".debounce(200)" in vm)
        assertTrue("HomeViewModel must group body hits by session", "searchHits" in vm && "store.search(q).groupBy" in vm)
        assertTrue("search flow must catch DB errors", ".catch { emit(emptyMap()) }" in vm)
    }

    @Test fun `drawer filter accepts title or body hits and shows a snippet`() {
        assertTrue("drawer must accept searchHits", "searchHits: Map<String, List<SearchHit>>? = null" in drawer)
        assertTrue("drawer filter must include body hits", "it.id in searchHits" in drawer)
        assertTrue("drawer must forward query to view model", "onSearchQuery(it)" in drawer)
        assertTrue("drawer must show the matching snippet", "snippet: String? = null" in drawer)
        assertTrue("drawer must pass the hit seq on open", "hits?.firstOrNull()?.seq" in drawer)
    }

    @Test fun `a search hit jumps to its turn and stops tail following`() {
        assertTrue("Conversation must resolve a hit seq to a turn", "fun turnIndexForSeq(seq: Long): Int?" in File("src/main/java/io/github/jackwener/dsh/core/session/Projection.kt").readText())
        val stream = File("src/main/java/io/github/jackwener/dsh/feature/conversation/Stream.kt").readText()
        assertTrue("ChatStream must accept a jump target", "jumpSeq: Long?" in stream)
        assertTrue("jump must stop tail following", "tailFollow.stopFollowing()" in stream)
        assertTrue("jump must resolve via the projection", "turnIndexForSeq(jumpSeq)" in stream)
        assertTrue("jump must consume once", "onJumpConsumed()" in stream)
        assertTrue("VM must carry the pending jump", "fun openHit(sessionId: String, seq: Long)" in vm && "fun consumeJump(sessionId: String)" in vm)
    }
}
