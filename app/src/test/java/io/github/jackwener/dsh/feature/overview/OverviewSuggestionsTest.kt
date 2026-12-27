package io.github.jackwener.dsh.feature.overview

import io.github.jackwener.dsh.core.session.ApprovalAudit
import io.github.jackwener.dsh.core.session.AuditEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Read-only suggestion contract; pure logic, no Compose. */
class OverviewSuggestionsTest {
    private val dayStart = 10_000L

    private fun entry(tool: String, result: String, time: Long = dayStart + 100L, key: String = "k") = AuditEntry(
        key = key, time = time, tool = tool, scope = ApprovalAudit.SCOPE_CARD,
        result = result, preset = "Full", risk = null, outward = null, stage = null, callId = null,
    )

    private val labels = OverviewSuggestionLabels(
        digestTitle = "Today",
        digestDetail = "%1\$d allowed · %2\$d denied",
        digestPrompt = "Summarize today read-only: %1\$d allowed, %2\$d denied; change nothing.",
        frictionTitle = "Analyze denials: %1\$s",
        frictionDetail = "%1\$d approvals · %2\$d denied",
        frictionPrompt = "Analyze read-only why %1\$s was denied (%2\$d times) and suggest tighter authorization; change nothing.",
    )

    @Test fun emptyAuditGivesNoSuggestions() {
        assertEquals(emptyList<OverviewSuggestion>(), overviewSuggestions(emptyList(), dayStart, labels))
        val older = listOf(entry("file_write", ApprovalAudit.RESULT_REJECTED, time = dayStart - 1L))
        assertEquals(emptyList<OverviewSuggestion>(), overviewSuggestions(older, dayStart, labels))
    }

    @Test fun allowOnlyGivesDigestOnly() {
        val rows = listOf(
            entry("file_read", ApprovalAudit.RESULT_ALLOWED_ONCE, key = "a"),
            entry("file_write", ApprovalAudit.RESULT_ALLOW_SESSION, key = "b"),
        )
        val out = overviewSuggestions(rows, dayStart, labels)
        assertEquals(1, out.size)
        assertEquals("digest", out[0].id)
        assertEquals("2 allowed · 0 denied", out[0].detail)
        assertEquals("Summarize today read-only: 2 allowed, 0 denied; change nothing.", out[0].prompt)
        assertTrue(out[0].prompt.length <= 240)
    }

    @Test fun denialsGiveDigestAndTopFrictionWithBoundedPrompt() {
        val rows = listOf(
            entry("shell_exec", ApprovalAudit.RESULT_REJECTED, key = "a"),
            entry("shell_exec", ApprovalAudit.RESULT_REJECTED, key = "b"),
            entry("shell_exec", ApprovalAudit.RESULT_REJECTED, key = "c"),
            entry("shell_exec", ApprovalAudit.RESULT_ALLOWED_ONCE, key = "d"),
            entry("file_read", ApprovalAudit.RESULT_REJECTED, key = "e"),
            entry("file_read", ApprovalAudit.RESULT_ALLOWED_ONCE, key = "f"),
        )
        val out = overviewSuggestions(rows, dayStart, labels)
        assertEquals(2, out.size)
        assertEquals("digest", out[0].id)
        assertEquals("2 allowed · 4 denied", out[0].detail)
        assertTrue(out[0].prompt.contains("4 denied"))
        assertEquals("friction:shell_exec", out[1].id)
        assertEquals("Analyze denials: shell_exec", out[1].title)
        assertEquals("4 approvals · 3 denied", out[1].detail)
        assertTrue(out[1].prompt.contains("shell_exec"))
        assertTrue(out[1].prompt.contains("change nothing"))
        assertTrue(out[1].prompt.length <= 240)
    }

    @Test fun longToolNameIsBoundedInPrompt() {
        val tool = "t".repeat(400)
        val out = overviewSuggestions(listOf(entry(tool, ApprovalAudit.RESULT_REJECTED)), dayStart, labels)
        assertEquals(2, out.size)
        assertTrue(out[1].prompt.length <= 240)
        assertTrue(out[1].prompt.contains("t".repeat(48)))
        assertEquals(2, overviewSuggestions(listOf(entry(tool, ApprovalAudit.RESULT_REJECTED)), dayStart).size)
    }
}
