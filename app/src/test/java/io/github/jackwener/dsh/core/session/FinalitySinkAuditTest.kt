package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.capability.ToolDescriptor
import io.github.jackwener.dsh.core.model.Risk
import kotlinx.serialization.json.buildJsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit must record the effective finality sink, not the raw descriptor flag. */
class FinalitySinkAuditTest {
    private fun ctx(tool: String) = ApprovalContext.build(
        tool = tool, args = "{}",
        descriptor = ToolDescriptor(name = tool, description = "", group = "", risk = Risk.write,
            inputSchema = buildJsonObject {}, needsUnlock = false,
            finalitySink = true, preflightVerifiable = true),
        outward = false, scope = ScopeKey("session"), untrusted = false,
        fullCapability = false, dispatchedArgsDigest = null, boundAt = 1L,
    )

    @Test fun `unrestricted tools lose finalitySink even with a true descriptor`() {
        assertFalse(ctx("adb_shell").finalitySink)
    }

    @Test fun `ordinary tools keep the descriptor finalitySink`() {
        assertTrue(ctx("file_write").finalitySink)
    }
}
