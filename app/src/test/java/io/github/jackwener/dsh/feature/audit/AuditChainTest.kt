package io.github.jackwener.dsh.feature.audit

import io.github.jackwener.dsh.core.session.ApprovalAudit
import io.github.jackwener.dsh.core.session.AuditEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Approval and execution records must read as one provenance chain without losing gaps. */
class AuditChainTest {
    private fun entry(
        key: String,
        result: String,
        stage: String = ApprovalAudit.STAGE_APPROVE,
        callId: String? = "call-1",
        sessionId: String = "s1",
        time: Long = 100L,
        tool: String = "file_read",
    ) = AuditEntry(
        key = key, time = time, tool = tool, scope = if (stage == ApprovalAudit.STAGE_EXECUTE) "execution" else "card",
        result = result, preset = "standard", risk = "read", outward = false, stage = stage,
        callId = callId, sessionId = sessionId, argsDigest = "abc123",
    )

    @Test fun `approval and execution pair in chronological order`() {
        val chains = auditChains(listOf(
            entry("e2", ApprovalAudit.EXEC_OK, stage = ApprovalAudit.STAGE_EXECUTE, time = 200L),
            entry("a1", ApprovalAudit.RESULT_ALLOWED_ONCE, time = 100L),
        ))
        assertEquals(1, chains.size)
        assertEquals("file_read", chains.single().tool)
        assertEquals(listOf("a1", "e2"), chains.single().entries.map { it.key })
        assertEquals(AuditChainState.Executed, chains.single().state)
        assertTrue(chains.single().gaps.isEmpty())
    }

    @Test fun `missing call ids stay standalone`() {
        val chains = auditChains(listOf(
            entry("a1", ApprovalAudit.RESULT_ALLOWED_ONCE, callId = null),
            entry("a2", ApprovalAudit.RESULT_REJECTED, callId = null),
        ))
        assertEquals(2, chains.size)
        assertEquals(AuditChainState.Allowed, chains.first { it.approvals.single().key == "a1" }.state)
        assertEquals(AuditChainState.Rejected, chains.first { it.approvals.single().key == "a2" }.state)
    }

    @Test fun `execution after reject keeps the chain visibly anomalous`() {
        val chain = auditChains(listOf(
            entry("a1", ApprovalAudit.RESULT_REJECTED, time = 100L),
            entry("e1", ApprovalAudit.EXEC_OK, stage = ApprovalAudit.STAGE_EXECUTE, time = 200L),
        )).single()
        assertEquals(AuditChainState.Warning, chain.state)
        assertTrue(chain.gaps.isNotEmpty())
        assertFalse(chain.gaps.isEmpty())
    }
}
