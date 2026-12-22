package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.ApprovalAudit
import io.github.jackwener.dsh.core.session.AuditEntry
import org.junit.Assert.assertEquals
import org.junit.Test

/** Audit-sheet filter contract; pure logic, no Compose. */
class AuditFilterTest {
    private fun entry(key: String, result: String, stage: String? = null) = AuditEntry(
        key = key, time = 1000L, tool = "file_write", scope = ApprovalAudit.SCOPE_CARD,
        result = result, preset = "Full", risk = null, outward = null, stage = stage, callId = null,
    )

    private val rows = listOf(
        entry("a", ApprovalAudit.RESULT_ALLOWED_ONCE),
        entry("b", ApprovalAudit.RESULT_ALLOW_SESSION),
        entry("c", ApprovalAudit.RESULT_REJECTED),
        entry("d", ApprovalAudit.EXEC_OK, ApprovalAudit.STAGE_EXECUTE),
    )

    @Test fun allKeepsEverything() {
        assertEquals(rows, filterAudit(rows, AuditFilter.All))
    }

    @Test fun allowedCoversBothAllowResults() {
        assertEquals(listOf(rows[0], rows[1]), filterAudit(rows, AuditFilter.Allowed))
    }

    @Test fun rejectedAndExecutionAreDistinct() {
        assertEquals(listOf(rows[2]), filterAudit(rows, AuditFilter.Rejected))
        assertEquals(listOf(rows[3]), filterAudit(rows, AuditFilter.Execution))
    }
}
