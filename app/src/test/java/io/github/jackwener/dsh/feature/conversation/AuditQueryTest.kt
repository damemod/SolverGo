package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.ApprovalAudit
import io.github.jackwener.dsh.core.session.AuditEntry
import io.github.jackwener.dsh.feature.audit.auditChains
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Chain-preserving audit filters must never fabricate gaps by filtering entries first. */
class AuditQueryTest {
    private fun entry(
        key: String,
        result: String,
        stage: String? = null,
        callId: String? = "c1",
        risk: String? = "sensitive",
        outward: Boolean? = false,
        source: String? = ApprovalAudit.SOURCE_ENGINE,
        time: Long = 1000L,
    ) = AuditEntry(
        key = key, time = time, tool = "clipboard_get", scope = ApprovalAudit.SCOPE_CARD,
        result = result, preset = "Full", risk = risk, outward = outward, stage = stage,
        callId = callId, source = source,
    )

    private val paired = listOf(
        entry("a1", ApprovalAudit.RESULT_ALLOWED_ONCE),
        entry("e1", ApprovalAudit.EXEC_OK, ApprovalAudit.STAGE_EXECUTE, time = 1001L),
    )

    @Test fun allowedAndExecutionViewsKeepTheIntactChainAndNoGaps() {
        val chains = auditChains(paired)
        assertEquals(1, chains.size)
        assertTrue(chains.single().gaps.isEmpty())
        assertEquals(1, filterAuditChains(chains, AuditQuery(result = AuditFilter.Allowed)).size)
        assertEquals(1, filterAuditChains(chains, AuditQuery(result = AuditFilter.Execution)).size)
        assertTrue(filterAuditChains(chains, AuditQuery(result = AuditFilter.Rejected)).isEmpty())
    }

    @Test fun riskOutwardAndSourceFilterWholeChains() {
        val chains = auditChains(paired)
        assertEquals(1, filterAuditChains(chains, AuditQuery(risk = "sensitive")).size)
        assertTrue(filterAuditChains(chains, AuditQuery(risk = "write")).isEmpty())
        assertEquals(0, filterAuditChains(chains, AuditQuery(outwardOnly = true)).size)
        assertEquals(1, filterAuditChains(chains, AuditQuery(source = ApprovalAudit.SOURCE_ENGINE)).size)
        assertTrue(filterAuditChains(chains, AuditQuery(source = ApprovalAudit.SOURCE_RULE_AGENT)).isEmpty())
    }

    @Test fun gapsOnlyKeepsOnlyChainsWithRealGaps() {
        val ledger = paired + entry("a2", ApprovalAudit.RESULT_ALLOWED_ONCE, callId = "c2", time = 2000L)
        val chains = auditChains(ledger)
        val gaps = filterAuditChains(chains, AuditQuery(gapsOnly = true))
        assertEquals(1, gaps.size)
        assertEquals("c2", gaps.single().callId)
    }
}
