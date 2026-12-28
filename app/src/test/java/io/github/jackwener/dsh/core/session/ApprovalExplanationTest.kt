package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.Risk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Why am I being asked?" must explain the actual policy basis from the decision snapshot. */
class ApprovalExplanationTest {
    private fun pending(risk: Risk = Risk.write) = PendingApproval(
        requestKey = "k", sessionId = "s", toolName = "file_write", callId = "c",
        reason = null, arguments = "{\"path\":\"/secret\"}", risk = risk, canAlwaysAllow = false,
    )

    @Test fun `dangerous outward unrestricted call lists every binding reason`() {
        val a = pending(Risk.dangerous).copy(outward = true, unrestricted = true, finalitySink = false,
            untrusted = true, preflightVerifiable = false, ruleId = "7")
        val keys = ApprovalExplanation.reasons(a).map { it.key }
        assertTrue(keys.containsAll(listOf("risk", "unrestricted_shell", "untrusted", "rule", "no_scope")))
        assertFalse("no duplicate shell alarm", keys.contains("shell_outward"))
        assertFalse(ApprovalExplanation.reasons(a).any { "/secret" in it.key.orEmpty() + it.arg.orEmpty() })
    }

    @Test fun `ordinary scoped call has no alarm reasons`() {
        val a = pending().copy(canAlwaysAllow = true, finalitySink = true, scope = ScopeKey("chat", "resource"))
        assertEquals(emptyList<Any>(), ApprovalExplanation.reasons(a))
    }

    @Test fun `privacy flow reflects source and outward egress`() {
        assertEquals("local", ApprovalExplanation.privacyFlow("setting_get", false))
        assertEquals("media", ApprovalExplanation.privacyFlow("screen_capture", false))
        assertEquals("text", ApprovalExplanation.privacyFlow("file_read", false))
        assertEquals("outward", ApprovalExplanation.privacyFlow("sms_send", true))
    }

    @Test fun `undo hint labels undoable irreversible and neutral calls`() {
        assertEquals(ApprovalExplanation.UndoHint.UNDOABLE, ApprovalExplanation.undoHint(pending().copy(toolName = "volume_set")))
        assertEquals(ApprovalExplanation.UndoHint.NONE, ApprovalExplanation.undoHint(pending().copy(toolName = "file_read")))
        assertEquals(ApprovalExplanation.UndoHint.IRREVERSIBLE, ApprovalExplanation.undoHint(pending(Risk.dangerous)))
        assertEquals(ApprovalExplanation.UndoHint.IRREVERSIBLE, ApprovalExplanation.undoHint(pending().copy(toolName = "sms_send", outward = true)))
    }
}
