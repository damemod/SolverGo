package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.search.SearchIndex
import io.github.jackwener.dsh.core.search.SearchIndex.IndexedEvent
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A1: FTS4 search rows are derived from displayed messages and queries map to AND-ed indexed terms. */
class SessionSearchTest {
    private fun msg(type: String, text: String, source: String = "user"): JsonObject {
        val content = buildJsonObject { putJsonArray("content") { add(buildJsonObject { put("type", "text"); put("text", text) }) } }
        return if (type == "user/message") JsonObject(content.toMutableMap().also { it["source"] = buildJsonObject { put("kind", source) } })
        else buildJsonObject { putJsonObject("message") { put("content", content.getValue("content")) } }
    }

    @Test fun `CJK text is bigrammed and queries AND their terms`() {
        val toks = SearchIndex.tokensOf("请帮我检查 会话搜索")
        assertTrue("b请帮" in toks && "b搜索" in toks && "w会话搜索检查".let { "u会" in toks })
        val m = SearchIndex.matchExpression("会话 搜索")!!
        assertTrue(m.contains("b会话") && m.contains("b搜索") && " AND " in m)
        assertEquals("u猫", SearchIndex.matchExpression("猫"))
        assertEquals("wa*", SearchIndex.matchExpression("A"))
        assertNull(SearchIndex.matchExpression("   "))
    }

    @Test fun `indexable rows only cover displayed user and assistant text`() {
        val uid = SearchIndex.entry("s", 1, "user/message", msg("user/message", "hello world"))
        assertNotNull(uid)
        assertTrue(uid!!.tokens.contains("whello"))
        assertNull("app prompts are hidden", SearchIndex.entry("s", 2, "user/message", msg("user/message", "[DSH] resume")))
        assertNull("steer markers are hidden", SearchIndex.entry("s", 3, "user/message", msg("user/message", "x", source = "app")))
        val aid = SearchIndex.entry("s", 4, "assistant/message", msg("assistant/message", "answer text"))
        assertNotNull(aid)
        val replaced = msg("assistant/message", "old").toMutableMap().apply { put("_surfaceOp", buildJsonObject { put("op", "replace") }) }
        assertNull("replacement markers are not content", SearchIndex.entry("s", 5, "assistant/message", JsonObject(replaced)))
    }

    @Test fun `an empty replace removes its range from the index and from a fork`() {
        val events = listOf(
            IndexedEvent(1, "user/message", msg("user/message", "first question")),
            IndexedEvent(2, "assistant/message", msg("assistant/message", "first answer")),
            IndexedEvent(3, "assistant/message", msg("assistant/message", "second answer")),
        )
        assertEquals(listOf(1L, 2L, 3L), SearchIndex.entriesFor("s", events).map { it.seq })
        val marker = JsonObject(buildJsonObject { putJsonObject("_surfaceOp") { put("op", "replace"); put("startSeq", 1); put("endSeq", 2) } })
        assertEquals(1L..2L, SearchIndex.removalRange("user/message", marker))
        assertEquals(listOf(3L), SearchIndex.entriesFor("s", events + IndexedEvent(4, "user/message", marker)).map { it.seq })
        val compact = JsonObject(buildJsonObject {
            putJsonObject("message") { putJsonArray("content") { add(JsonObject(buildJsonObject { put("type", "text"); put("text", "x") })) } }
            putJsonObject("_surfaceOp") { put("op", "replace") }
        })
        assertNull("non-empty replace hides nothing", SearchIndex.removalRange("assistant/message", compact))
    }

    @Test fun `snippet centers on the first matching term`() {
        val text = "x".repeat(300) + " needle " + "y".repeat(300)
        val snip = SearchIndex.snippet(text, "NEEDLE", maxChars = 80)
        assertTrue(snip.startsWith("…") && snip.endsWith("…") && snip.contains("needle"))
        assertTrue(snip.length <= 82)
        assertEquals("short", SearchIndex.snippet(" short ", "x"))
    }

    @Test fun `v7 events backfill into FTS and match with FTS4`() {
        val c = java.sql.DriverManager.getConnection("jdbc:sqlite::memory:")
        c.createStatement().use { it.execute("CREATE VIRTUAL TABLE message_fts USING FTS4(sessionId, seq, tokens, text, notindexed=sessionId, notindexed=seq, notindexed=text, tokenize=unicode61)") }
        val e1 = SearchIndex.entry("s1", 1, "user/message", msg("user/message", "帮我检查会话搜索功能"))!!
        val e2 = SearchIndex.entry("s1", 2, "assistant/message", msg("assistant/message", "The parser works."))!!
        for (e in listOf(e1, e2))
            c.createStatement().use { it.execute("INSERT INTO message_fts(sessionId, seq, tokens, text) VALUES ('s1', ${e.seq}, '${e.tokens}', 'x')") }
        fun hits(q: String): List<Long> {
            val m = SearchIndex.matchExpression(q) ?: return emptyList()
            val out = mutableListOf<Long>()
            c.createStatement().use { st -> st.executeQuery("SELECT seq FROM message_fts WHERE tokens MATCH '$m' ORDER BY seq").use { rs -> while (rs.next()) out += rs.getLong(1) } }
            return out
        }
        assertEquals(listOf(1L), hits("会话搜索"))
        assertEquals(listOf(1L), hits("会话"))
        assertEquals(listOf(1L), hits("会话 功能"))
        assertEquals(listOf(2L), hits("parser"))
        assertFalse(SearchIndex.tokensOf("The parser works.").isEmpty())
        c.close()
    }

}
