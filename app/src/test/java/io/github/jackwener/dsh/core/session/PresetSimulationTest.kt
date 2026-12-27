package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset
import org.junit.Assert.assertEquals
import org.junit.Test

class PresetSimulationTest {
    private fun e(tool: String, risk: String, scope: String = ApprovalAudit.SCOPE_PRESET, sessionId: String = "") = AuditEntry(
        key = "a1", time = 1L, tool = tool, scope = scope, sessionId = sessionId,
        result = ApprovalAudit.RESULT_ALLOWED_ONCE, preset = "full",
        risk = risk, outward = false, stage = ApprovalAudit.STAGE_APPROVE,
        callId = null, source = null,
    )

    @Test fun `tightening from Full to Ask reports newly blocked calls`() {
        val sim = simulatePresetChange(
            listOf(e("file_read", "read"), e("file_write", "write"), e("file_read", "read", "card")),
            PermissionPreset.Full, PermissionPreset.Ask,
        )
        assertEquals(2, sim.sampled)
        assertEquals(0, sim.newlyAllowed)
        assertEquals(1, sim.newlyBlocked)
    }

    @Test fun `loosening reports newly allowed calls and ignores non-preset scopes`() {
        val sim = simulatePresetChange(
            listOf(e("file_write", "write"), e("web_fetch", "write", ApprovalAudit.SCOPE_CARD)),
            PermissionPreset.Ask, PermissionPreset.Full,
        )
        assertEquals(1, sim.sampled)
        assertEquals(1, sim.newlyAllowed)
        assertEquals(0, sim.newlyBlocked)
    }

    @Test fun `session-scoped preview replays only that session and names affected tools`() {
        val entries = listOf(e("file_write", "write", sessionId = "s1"), e("file_write", "write", sessionId = "s2"))
        val sim = simulatePresetChange(entries, PermissionPreset.Ask, PermissionPreset.Full, sessionId = "s1")
        assertEquals(1, sim.sampled)
        assertEquals(1, sim.newlyAllowed)
        assertEquals(listOf("file_write"), sim.affectedTools)
    }
}
