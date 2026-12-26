package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ApprovalReconcilerTest {
    private fun approval(
        callId: String,
        result: String = ApprovalAudit.RESULT_ALLOWED_ONCE,
        tool: String = "file_read",
        digest: String? = "d1",
        source: String = ApprovalAudit.SOURCE_ENGINE,
    ) = AuditEntry(
        key = "a-$callId", time = 10L, tool = tool, scope = ApprovalAudit.SCOPE_CARD,
        result = result, preset = "balanced", risk = "read", outward = false,
        stage = ApprovalAudit.STAGE_APPROVE, callId = callId, source = source, argsDigest = digest,
    )

    private fun execution(
        callId: String,
        tool: String = "file_read",
        result: String = ApprovalAudit.EXEC_OK,
        digest: String? = "d1",
        source: String = ApprovalAudit.SOURCE_ENGINE,
    ) = AuditEntry(
        key = "e-$callId", time = 20L, tool = tool, scope = ApprovalAudit.SCOPE_EXECUTION,
        result = result, preset = "balanced", risk = null, outward = null,
        stage = ApprovalAudit.STAGE_EXECUTE, callId = callId, source = source, argsDigest = digest,
    )

    @Test fun `matching approval and execution has no gaps`() {
        assertTrue(ApprovalReconciler.reconcile(listOf(approval("c1"), execution("c1"))).isEmpty())
    }

    @Test fun `rule steps execution without approval is expected`() {
        assertTrue(ApprovalReconciler.reconcile(listOf(execution("s1", source = ApprovalAudit.SOURCE_RULE_STEPS))).isEmpty())
    }

    @Test fun `missing approval, not executed and failure are reported`() {
        val missing = ApprovalReconciler.reconcile(listOf(execution("c1"))).single()
        assertEquals(ApprovalReconciler.Kind.MISSING_APPROVAL, missing.kind)
        val pending = ApprovalReconciler.reconcile(listOf(approval("c2"))).single()
        assertEquals(ApprovalReconciler.Kind.APPROVED_NOT_EXECUTED, pending.kind)
        val failed = ApprovalReconciler.reconcile(listOf(approval("c3"), execution("c3", result = ApprovalAudit.EXEC_ERROR))).single()
        assertEquals(ApprovalReconciler.Kind.EXECUTION_FAILED, failed.kind)
    }

    @Test fun `rejected then executed and digest mismatch are reported`() {
        val rejected = ApprovalReconciler.reconcile(
            listOf(approval("c1", result = ApprovalAudit.RESULT_REJECTED), execution("c1")),
        ).single()
        assertEquals(ApprovalReconciler.Kind.EXECUTED_AFTER_REJECT, rejected.kind)
        val mismatch = ApprovalReconciler.reconcile(listOf(approval("c2"), execution("c2", digest = "d2"))).single()
        assertEquals(ApprovalReconciler.Kind.DIGEST_MISMATCH, mismatch.kind)
        val toolMismatch = ApprovalReconciler.reconcile(listOf(approval("c3"), execution("c3", tool = "file_write"))).single()
        assertEquals(ApprovalReconciler.Kind.TOOL_MISMATCH, toolMismatch.kind)
    }
}
