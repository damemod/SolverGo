package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * A1: drawer search must match message bodies, not just session titles. Guard the source facts:
 * the DAO extracts only text blocks via SQLite JSON1 (so structural keys like "text"/"type" cannot
 * match every session), the store escapes LIKE wildcards, the VM debounces and survives DB errors,
 * and the drawer's filter accepts body hits.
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
        assertTrue("DAO must expose search()", "suspend fun search(pattern: String): List<String>" in dao)
    }

    @Test fun `store escapes LIKE wildcards before search`() {
        assertTrue("SessionStore must expose search", "suspend fun search(q: String): List<String>" in store)
        assertTrue("store must escape backslash", "q.replace(\"\\\\\", \"\\\\\\\\\")" in store)
        assertTrue("store must escape percent", "replace(\"%\", \"\\\\%\")" in store)
        assertTrue("store must escape underscore", "replace(\"_\", \"\\\\_\")" in store)
        assertTrue("store must wrap with percent", "dao.search(\"%\$escaped%\")" in store)
    }

    @Test fun `view model debounces and survives search errors`() {
        assertTrue("HomeViewModel must debounce queries", ".debounce(200)" in vm)
        assertTrue("HomeViewModel must filter by body-hit ids", "searchIds" in vm && "store.search(q)" in vm)
        assertTrue("search flow must catch DB errors", ".catch { emit(emptySet()) }" in vm)
    }

    @Test fun `drawer filter accepts title or body hits`() {
        assertTrue("drawer must accept searchIds", "searchIds: Set<String>? = null" in drawer)
        assertTrue("drawer filter must include body hits", "it.id in searchIds" in drawer)
        assertTrue("drawer must forward query to view model", "onSearchQuery(it)" in drawer)
    }
}
