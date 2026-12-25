package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.data.EventEntity
import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-34: global and session frequency cards share one deterministic aggregation of tool/call metadata. */
class CommandFrequencyTest {
    private fun call(seq: Long, name: String, arguments: String? = null): EventEntity {
        val data = buildJsonObject {
            put("name", name)
            if (arguments != null) put("arguments", arguments)
        }
        return EventEntity("s", seq, "tool/call", data.toString())
    }

    @Test
    fun emptyAndNonToolEvents() {
        val s = CommandFrequency.summarizeEntities(emptyList())
        assertTrue(s.isEmpty)
        assertEquals(0, s.distinct)
        assertEquals(emptyList<FrequencyRow>(), s.top)

        val s2 = CommandFrequency.summarizeEntities(listOf(
            EventEntity("s", 1, "app/audit", """{"tool":"sms_send"}"""),
            EventEntity("s", 2, "tool/result", """{"name":"file_read"}"""),
            EventEntity("s", 3, "tool/call", """{"arguments":"{}"}"""),
            EventEntity("s", 4, "tool/call", "not json"),
        ))
        assertTrue(s2.isEmpty)
    }

    @Test
    fun countsSortsAndRatios() {
        val events = listOf(
            call(1, "file_read"), call(2, "file_read"), call(3, "file_read"),
            call(4, "screen_tap"), call(5, "screen_tap"),
            call(6, "sms_send"),
            EventEntity("s", 7, "assistant/message", """{"content":[]}"""),
        )
        val s = CommandFrequency.summarizeEntities(events, limit = 3)
        assertEquals(6, s.total)
        assertEquals(3, s.distinct)
        assertEquals(listOf("file_read", "screen_tap", "sms_send"), s.top.map { it.command })
        assertEquals(listOf(3, 2, 1), s.top.map { it.count })
        assertEquals(0.5f, s.top[0].ratio, 0.001f)
        assertEquals(1f / 3f, s.top[1].ratio, 0.001f)
        assertEquals(1f / 6f, s.top[2].ratio, 0.001f)
    }

    @Test
    fun adbOpRefinesByOpAndFallsBackOnMalformedArgs() {
        val events = listOf(
            call(1, "adb_op", """{"op":"SETTINGS_GET","args":{"key":"a"}}"""),
            call(2, "adb_op", """{"op":"SETTINGS_GET","args":{"key":"b"}}"""),
            call(3, "adb_op", """{"op":"PM_LIST"}"""),
            call(4, "adb_op", """{"op":"BAD\nOP"}"""),
            call(5, "adb_op", "broken"),
        )
        val s = CommandFrequency.summarizeEntities(events)
        val parsed = RpcJson.parseToJsonElement(events[0].json) as JsonObject
        assertEquals("""{"op":"SETTINGS_GET","args":{"key":"a"}}""", parsed.s("arguments"))
        assertEquals("SETTINGS_GET", parseArgs(parsed.s("arguments"))?.s("op"))
        assertEquals(5, s.total)
        // Two malformed args fall back to `adb_op` (2), tying with SETTINGS_GET (2); stable key order wins.
        assertEquals(listOf("adb_op", "adb_op·SETTINGS_GET", "adb_op·PM_LIST"), s.top.map { it.command })
        assertEquals(listOf(2, 2, 1), s.top.map { it.count })
        assertTrue(s.top.none { it.command.contains("a") && it.command.contains("key") })
        assertTrue(s.top.none { it.command.contains('\n') })
    }

    @Test
    fun stableTieBreakAndLimit() {
        val events = listOf(call(1, "z_tool"), call(2, "a_tool"), call(3, "m_tool"))
        val s = CommandFrequency.summarizeEntities(events, limit = 2)
        assertEquals(listOf("a_tool", "m_tool"), s.top.map { it.command })
        assertEquals(3, s.distinct)
    }

    @Test
    fun sessionAndGlobalUseTheSameReducer() {
        val db = listOf(
            call(1, "file_read"), call(2, "file_read"),
            call(3, "adb_op", """{"op":"SETTINGS_GET"}"""),
            EventEntity("s", 4, "assistant/message", "{}"),
        )
        val logged = db.map { LoggedEvent(it.seq, it.type, it.time, RpcJson.parseToJsonElement(it.json) as JsonObject) }
        assertEquals(CommandFrequency.summarizeEntities(db), CommandFrequency.summarize(logged))
    }
}
