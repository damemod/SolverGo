package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.data.MemoryEntry
import io.github.jackwener.dsh.core.data.MemoryKind
import io.github.jackwener.dsh.core.data.MemoryLogic
import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Memory snapshots are logged as engine input for audit, but never appear as the user's own words. */
class MemorySnapshotProjectionTest {
    private fun ev(seq: Long, type: String, json: String) =
        LoggedEvent(seq, type, seq * 1000, RpcJson.parseToJsonElement(json) as JsonObject)

    @Test fun `snapshot block is hidden from userTextOf and from human prompt detection`() {
        val snapshot = MemoryLogic.snapshot(listOf(MemoryEntry("语言", "中文", MemoryKind.Preference)), "你好", now = 1000L)
        assertTrue(snapshot.startsWith(AppContextBlocks.MEMORY_PREFIX))
        assertTrue(AppContextBlocks.isAppContext(snapshot))
        val content = buildJsonArray {
            add(buildJsonObject { put("type", "text"); put("text", snapshot) })
            add(buildJsonObject { put("type", "text"); put("text", "${CardNotes.PREFIX}undo") })
            add(buildJsonObject { put("type", "text"); put("text", "整理相册") })
        }
        assertEquals("整理相册", userTextOf(content))

        val e = LoggedEvent(1, "user/message", 1000L, buildJsonObject {
            put("source", buildJsonObject { put("kind", "user") })
            putJsonArray("content") { content.forEach { add(it) } }
        })
        assertTrue(e.isHumanPrompt())
        assertFalse(LoggedEvent(2, "user/message", 2000L, buildJsonObject {
            put("source", buildJsonObject { put("kind", "runtime-context") })
            putJsonArray("content") { content.forEach { add(it) } }
        }).isHumanPrompt())
        assertTrue(ev(3, "user/message", """{"source":{"kind":"user"},"content":[{"type":"text","text":"整理相册"}]}""").isHumanPrompt())
    }
}
