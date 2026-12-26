package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.Risk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Stop-time account: counts real effects and pending calls, never echoes untrusted content. */
class StopSummaryTest {
    private fun call(seq: Long, id: String, name: String, args: String = "{}") =
        StopSummary.Event(seq, "tool/call", """{"callId":"$id","name":"$name","arguments":"$args"}""")

    private fun result(seq: Long, id: String, error: Boolean = false) =
        StopSummary.Event(seq, "tool/result", """{"message":{"toolCallId":"$id","isError":$error}}""")

    private val risk = { name: String -> if (name.startsWith("screen_") || name == "file_read") Risk.read else Risk.write }

    @Test fun `counts completed changed and failed calls plus pending ones`() {
        val events = listOf(
            call(1, "a", "file_read"),
            result(2, "a"),
            call(3, "b", "sms_send"),
            result(4, "b"),
            call(5, "c", "setting_put"),
            result(6, "c", error = true),
            call(7, "d", "screen_tap"),
        )
        val r = StopSummary.fromEvents(events, risk)
        assertEquals(2, r.done)
        assertEquals(1, r.changed)
        assertEquals(1, r.errors)
        assertEquals(listOf("screen_tap"), r.pending)
        assertTrue(r.summary!!.contains("已完成 2 次"))
        assertTrue(r.summary.contains("1 次改动或发送"))
        assertTrue(r.summary.contains("1 次失败"))
        assertTrue(r.summary.contains("未完成：screen_tap"))
    }

    @Test fun `arguments and tool results never leak into the summary`() {
        val secret = "身份证 110101199001011234 密码 123456"
        val events = listOf(
            call(1, "a", "sms_send", """{"body":"$secret"}"""),
            StopSummary.Event(2, "tool/result", """{"message":{"toolCallId":"a","content":[{"type":"text","text":"$secret"}]}}"""),
            StopSummary.Event(3, "assistant/message", """{"message":{"content":[{"type":"text","text":"$secret"}]}}"""),
        )
        val r = StopSummary.fromEvents(events, risk)
        assertFalse(r.summary!!.contains(secret))
        assertFalse(r.summary.contains("110101"))
        assertFalse(r.summary.contains("123456"))
    }

    @Test fun `empty or read-only stopped run has no summary`() {
        assertNull(StopSummary.fromEvents(emptyList(), risk).summary)
        assertNull(StopSummary.fromEvents(listOf(call(1, "a", "file_read"), result(2, "a")), risk).summary)
    }

    @Test fun `unknown tool risk is counted as changed and pending names are bounded`() {
        val events = listOf(call(1, "a", "mcp__send"), result(2, "a")) +
            (1..5).map { call(10 + it.toLong(), "p$it", "tool_$it") }
        val r = StopSummary.fromEvents(events, risk)
        assertEquals(1, r.changed)
        assertEquals(5, r.pending.size)
        assertTrue(r.summary!!.contains("等 5 项"))
    }
}
