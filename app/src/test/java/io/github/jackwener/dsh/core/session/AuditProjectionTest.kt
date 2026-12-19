package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * M4/A-2: `app/audit` is a sibling projection of the session log, not a chat message.
 *
 * The ledger is written by SessionStore.approve() (ApprovalAudit.record). These lock the read side:
 * one entry per record, fields faithful, no turn invented, and unknown scope/result values survive
 * verbatim so a future authorization surface (SAF) needs no projection change.
 */
class AuditProjectionTest {
    private fun ev(seq: Long, type: String, json: String, time: Long = seq * 1000) =
        LoggedEvent(seq, type, time, RpcJson.parseToJsonElement(json) as JsonObject)

    private fun audit(seq: Long, json: String, time: Long = seq * 1000) = ev(seq, ApprovalAudit.TYPE, json, time)

    @Test fun `an audit record is one entry and never a conversation turn`() {
        val events = listOf(
            ev(0, "turn/start", """{"turn":1}"""),
            ev(1, "user/message", """{"source":{"kind":"user"},"content":[{"type":"text","text":"hi"}]}"""),
            audit(-1, """{"tool":"file_write","scope":"card","result":"allowed-once","preset":"workspace-write","risk":"write","outward":false,"stage":"approve","callId":"c1"}""", 1500),
            ev(2, "turn/end", """{"turn":1,"reason":{"kind":"completed"}}"""),
        )
        val conv = Projector.conversation(events, running = false)
        assertEquals("audit is not a chat message", 1, conv.turns.size)
        assertEquals(1, conv.audit.size)
        val a = conv.audit.single()
        assertEquals("a-1", a.key)
        assertEquals(1500L, a.time)
        assertEquals("file_write", a.tool)
        assertEquals("card", a.scope)
        assertEquals("allowed-once", a.result)
        assertEquals("workspace-write", a.preset)
        assertEquals("write", a.risk)
        assertEquals(false, a.outward)
        assertEquals("approve", a.stage)
        assertEquals("c1", a.callId)
    }

    @Test fun `unknown scope and result survive verbatim so a new surface needs no change`() {
        // A future SAF / execution-point verdict writes a scope/result this build has never seen.
        // If the projection mapped to a sealed enum it would drop or mislabel them; raw strings keep them.
        val events = listOf(
            audit(-1, """{"tool":"file_read","scope":"saf-grant","result":"granted-once","preset":"saf"}"""),
            audit(-2, """{"tool":"sms_send","scope":"execute","result":"denied","preset":"rule"}"""),
        )
        val audit = Projector.conversation(events, running = false).audit
        assertEquals(2, audit.size)
        assertEquals("saf-grant", audit[0].scope)
        assertEquals("granted-once", audit[0].result)
        assertNull("optional risk absent", audit[0].risk)
        assertNull("optional outward absent", audit[0].outward)
        assertNull("optional callId absent", audit[0].callId)
        assertEquals("execute", audit[1].scope)
        assertEquals("denied", audit[1].result)
    }

    @Test fun `source and ruleId survive projection and old records default to null`() {
        // C1: the read side carries the new fields; a pre-C1 record without them stays readable.
        val events = listOf(
            audit(-1, """{"tool":"adb_shell","scope":"unattended","result":"allowed-once","preset":"7","stage":"approve","source":"rule-agent","ruleId":"7"}"""),
            audit(-2, """{"tool":"file_write","scope":"execute","result":"ok","preset":"workspace-write","stage":"execute","source":"engine","callId":"c-2"}"""),
            audit(-3, """{"tool":"file_read","scope":"card","result":"allowed-once","preset":"workspace-write","stage":"approve"}"""),
        )
        val a = Projector.conversation(events, running = false).audit
        assertEquals(3, a.size)
        assertEquals("rule-agent", a[0].source)
        assertEquals("7", a[0].ruleId)
        assertEquals("engine", a[1].source)
        assertNull("engine execution has no ruleId", a[1].ruleId)
        assertEquals("execute", a[1].stage)
        assertNull("legacy record has no source", a[2].source)
        assertNull("legacy record has no ruleId", a[2].ruleId)
    }

    @Test fun `an audit-only session has no turns but a full ledger`() {
        // A plugin's background root session can carry audits with no chat at all (forcePersist).
        val events = listOf(
            audit(-1, """{"tool":"adb_shell","scope":"unattended","result":"rejected","preset":"rule","outward":true}""", 100),
            audit(-2, """{"tool":"file_read","scope":"preset","result":"allowed-once","preset":"read-only"}""", 200),
        )
        val conv = Projector.conversation(events, running = false)
        assertTrue(conv.turns.isEmpty())
        assertEquals(2, conv.audit.size)
        assertEquals("in log order, oldest first", "adb_shell", conv.audit[0].tool)
        assertEquals("file_read", conv.audit[1].tool)
        assertEquals(true, conv.audit[0].outward)
        assertFalse("no outward flag on the second", conv.audit[1].outward ?: false)
    }
}
