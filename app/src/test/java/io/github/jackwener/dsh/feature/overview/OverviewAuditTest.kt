package io.github.jackwener.dsh.feature.overview

import io.github.jackwener.dsh.core.data.EventEntity
import io.github.jackwener.dsh.core.engine.RpcJson
import io.github.jackwener.dsh.core.session.Projector
import io.github.jackwener.dsh.feature.overview.frictionByTool
import io.github.jackwener.dsh.feature.overview.dailyDigest
import io.github.jackwener.dsh.feature.overview.auditGroup
import io.github.jackwener.dsh.feature.overview.approvalRows
import io.github.jackwener.dsh.core.session.ApprovalAudit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Global audit rows must keep their session so the overview can jump straight back to the turn. */
class OverviewAuditTest {
    @Test fun `auditEntry keeps sessionId and never carries arguments`() {
        val json = """{"tool":"file_write","scope":"Change","result":"allow","risk":"high","ruleId":"7"}"""
        val e = EventEntity("sess-42", 9L, "app/audit", json, 123L)
        val a = Projector.auditEntry("a${e.seq}", e.time,
            RpcJson.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject, e.sessionId)
        assertEquals("a9", a.key)
        assertEquals("sess-42", a.sessionId)
        assertEquals("file_write", a.tool)
        assertEquals("allow", a.result)
        assertEquals("7", a.ruleId)
        assertNull(a.outward)
    }

    @Test fun `friction ranking surfaces denied tools first`() {
        fun entry(tool: String, result: String) = Projector.auditEntry("a1", 1L,
            RpcJson.parseToJsonElement("""{"tool":"$tool","result":"$result"}""") as kotlinx.serialization.json.JsonObject)
        val ranked = frictionByTool(listOf(
            entry("file_read", "allow"), entry("file_read", "allow"), entry("file_read", "allow"),
            entry("sms_send", "deny"), entry("sms_send", "allow"),
        ))
        assertEquals("sms_send", ranked.first().tool)
        assertEquals(1, ranked.first().denied)
    }

    @Test fun `daily digest counts only today`() {
        fun entry(time: Long, result: String) = Projector.auditEntry("a1", time,
            RpcJson.parseToJsonElement("""{"tool":"file_read","result":"$result"}""") as kotlinx.serialization.json.JsonObject)
        val d = dailyDigest(listOf(entry(1000L, "allow"), entry(1001L, "deny"), entry(999L, "allow")), 1000L)
        assertEquals(1 to 1, d)
    }

    /** Regression: canonical ApprovalAudit results used to fall through to "other". */
    @Test fun `canonical approval results are grouped, not other`() {
        assertEquals("allow", auditGroup(ApprovalAudit.RESULT_ALLOWED_ONCE))
        assertEquals("session", auditGroup(ApprovalAudit.RESULT_ALLOW_SESSION))
        assertEquals("deny", auditGroup(ApprovalAudit.RESULT_REJECTED))
        fun entry(tool: String, result: String) = Projector.auditEntry("a1", 1L,
            RpcJson.parseToJsonElement("""{"tool":"$tool","result":"$result"}""") as kotlinx.serialization.json.JsonObject)
        val ranked = frictionByTool(listOf(entry("sms_send", ApprovalAudit.RESULT_REJECTED), entry("file_read", ApprovalAudit.RESULT_ALLOWED_ONCE)))
        assertEquals(1, ranked.first().denied)
        fun entryAt(time: Long, result: String) = Projector.auditEntry("a1", time,
            RpcJson.parseToJsonElement("""{"tool":"file_read","result":"$result"}""") as kotlinx.serialization.json.JsonObject)
        assertEquals(2, dailyDigest(listOf(
            entryAt(1000L, ApprovalAudit.RESULT_ALLOWED_ONCE),
            entryAt(1000L, ApprovalAudit.RESULT_REJECTED),
            entryAt(999L, ApprovalAudit.RESULT_REJECTED),
        ), 1000L).let { it.first + it.second })
    }

    @Test fun `approval charts exclude execution-point records`() {
        val json = """{"tool":"file_read","result":"ok","stage":"execute"}"""
        val exec = Projector.auditEntry("a1", 1L,
            RpcJson.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject)
        val approve = Projector.auditEntry("a2", 2L,
            RpcJson.parseToJsonElement("""{"tool":"file_read","result":"allowed-once","stage":"approve"}""") as kotlinx.serialization.json.JsonObject)
        assertEquals(listOf(approve), approvalRows(listOf(exec, approve)))
    }
}
