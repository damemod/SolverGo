package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.capability.ToolDescriptor
import io.github.jackwener.dsh.core.capability.ToolSources
import io.github.jackwener.dsh.core.capability.ToolChannel
import io.github.jackwener.dsh.core.model.Risk
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards the exact derived predicates of the approval context (equivalent to the prior scattered locals). */
class ApprovalContextTest {
    private fun descriptor(preflightVerifiable: Boolean = true, finalitySink: Boolean = true) = ToolDescriptor(
        name = "adb_shell", group = "system", description = "shell", inputSchema = JsonObject(emptyMap()),
        risk = Risk.write, needsUnlock = false, finalitySink = finalitySink, channel = ToolChannel.SHELL,
        preflightVerifiable = preflightVerifiable,
    )

    @Test fun `full-capability opt-in preserves the presetOnce exception for unverifiable shell`() {
        val full = ApprovalContext.build("adb_shell", """{"command":"dumpsys battery"}""",
            descriptor(preflightVerifiable = false), outward = true,
            scope = ScopeKey("adb_shell"), untrusted = false, fullCapability = true,
            dispatchedArgsDigest = "d", boundAt = 1L)
        assertTrue(full.unverifiable)
        assertFalse("full capability must keep presetOnce=false for shell", full.presetOnce)
        assertFalse(full.canDelegate)
        assertTrue(full.unrestrictedOptIn)
        assertFalse("unrestricted tool must never get a session grant", full.canDelegate)

        val restricted = ApprovalContext.build("adb_shell", """{"command":"dumpsys battery"}""",
            descriptor(preflightVerifiable = false), outward = true,
            scope = ScopeKey("adb_shell"), untrusted = false, fullCapability = false,
            dispatchedArgsDigest = "d", boundAt = 1L)
        assertTrue(restricted.presetOnce)
    }

    @Test fun `untrusted turn blocks delegation but preserves pinned semantics`() {
        val ctx = ApprovalContext.build("file_write", """{"path":"/sdcard/a.txt","content":"hi"}""",
            null, outward = false, scope = ScopeKey("file_write", "/sdcard/**"),
            untrusted = true, fullCapability = false, dispatchedArgsDigest = "d", boundAt = 1L)
        assertFalse(ctx.canDelegate)
        assertTrue(ctx.intent.confidence)
        assertEquals("d", ctx.consent.dispatchedArgsDigest)
        assertEquals(ctx.intent.digest(), ctx.consent.displayedIntentDigest)
    }

    @Test fun `content source labels are audit annotations only`() {
        assertEquals("local_structured", ToolSources.sourceOf("device_status"))
        assertEquals("local_notes", ToolSources.sourceOf("app_note"))
        assertEquals("external_media", ToolSources.sourceOf("screen_capture"))
        assertEquals("external_text", ToolSources.sourceOf("file_read"))
        assertFalse("local notes are not an untrusted source", ToolSources.isUntrusted("app_note"))
        assertFalse("local structured facts do not taint", ToolSources.carriesUntrusted("location_get",
            io.github.jackwener.dsh.core.capability.ToolResult(true, listOf(io.github.jackwener.dsh.core.capability.Content.Text("lat=1")))))
    }
}
