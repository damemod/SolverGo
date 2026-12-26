package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** A steered turn keeps a bounded snippet of its interrupted stream in the new turn. */
class SteeredDraftProjectionTest {
    private fun ev(seq: Long, type: String, json: String, time: Long = seq * 1000) =
        LoggedEvent(seq, type, time, RpcJson.parseToJsonElement(json) as JsonObject)

    @Test fun `steering into a running turn preserves a bounded draft notice`() {
        val draft = "x".repeat(300)
        val events = listOf(
            ev(1, "turn/start", """{"turn":1}"""),
            ev(2, "user/message", """{"id":"m1","source":{"kind":"user"},"content":[{"type":"text","text":"first"}]}"""),
            ev(3, "assistant/message", """{"message":{"content":[{"type":"text","text":"$draft"}]}}"""),
            ev(4, "user/message", """{"id":"m2","source":{"kind":"user"},"content":[{"type":"text","text":"steer"}]}"""),
        )
        val turns = Projector.conversation(events, running = true).turns
        assertEquals(2, turns.size)
        assertEquals(TurnStatus.Steered, turns[0].status)
        assertEquals("steer", turns[1].user?.text)
        val notice = turns[1].blocks.filterIsInstance<Block.Notice>().singleOrNull { it.kind == STEERED_DRAFT }
        assertTrue("interrupted stream must stay visible", notice != null)
        assertEquals(160, notice!!.text.length)
    }
}
