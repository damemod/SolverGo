package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.capability.Frame
import io.github.jackwener.dsh.core.capability.ToolDescriptor
import io.github.jackwener.dsh.core.capability.UiElement
import io.github.jackwener.dsh.core.capability.ToolSources
import io.github.jackwener.dsh.core.capability.ToolChannel
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.PermissionPreset
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Guards the exact derived predicates of the approval context (equivalent to the prior scattered locals). */
class ApprovalContextTest {
    private fun descriptor(name: String = "adb_shell", preflightVerifiable: Boolean = true,
                           finalitySink: Boolean = true) = ToolDescriptor(
        name = name, group = "system", description = "shell", inputSchema = JsonObject(emptyMap()),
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

    @Test fun `read-only call is not unverifiable merely because its descriptor lacks preflight probes`() {
        val read = descriptor(name = "adb_op", preflightVerifiable = false).copy(risk = Risk.read)
        val ctx = ApprovalContext.build("adb_op", """{"op":"getprop"}""", read,
            outward = false, scope = ScopeKey("adb_op"), untrusted = false, fullCapability = false,
            dispatchedArgsDigest = "d", boundAt = 1L)
        assertEquals(Risk.read, ctx.risk)
        assertFalse(ctx.unverifiable)
        assertFalse(ctx.presetOnce)
        assertTrue("read-only calls have no side-effect premise to pre-verify",
            ApprovalPolicy.presetAutoAllows("adb_op", PermissionPreset.Full, ctx.risk, false,
                ctx.presetOnce, ctx.unrestricted, ctx.unrestrictedOptIn))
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

    @Test fun `outward and automation writes never offer a persistent grant`() {
        val clipboard = ApprovalContext.build("clipboard_set", """{"text":"hi"}""",
            descriptor("clipboard_set"), outward = true, scope = ScopeKey("clipboard_set"),
            untrusted = false, fullCapability = false, dispatchedArgsDigest = "d", boundAt = 1L)
        assertFalse("outward calls must not show an always-allow option", clipboard.canDelegate)
        val rule = ApprovalContext.build("rule_create", """{"rule":{"name":"r"}}""",
            descriptor("rule_create"), outward = false, scope = ScopeKey("rule_create"),
            untrusted = false, fullCapability = false, dispatchedArgsDigest = "d", boundAt = 1L)
        assertFalse("automation writes must not show an always-allow option", rule.canDelegate)
        val privateWrite = ApprovalContext.build("file_write", """{"path":"/data/local/tmp/a.txt","content":"hi"}""",
            descriptor("file_write"), outward = false, scope = ScopeKey("file_write", "/data/local/tmp/**"),
            untrusted = false, fullCapability = false, dispatchedArgsDigest = "d", boundAt = 1L)
        assertTrue("ordinary private writes remain delegable", privateWrite.canDelegate)
    }

    @Test fun `consequence-graded screen tap is never preset-auto-allowed or delegable`() {
        val send = UiElement("android.widget.Button", "Send", null, "com.example.app:id/btn_send", 10, 20, flags = listOf("click"))
        val frame = Frame(1, "com.example.app", listOf(send), listOf("e12"))
        val ctx = ApprovalContext.build("screen_tap", """{"node":"e12"}""",
            descriptor("screen_tap"), outward = false, scope = ScopeKey("screen_tap", "e12"),
            untrusted = false, fullCapability = false, dispatchedArgsDigest = "d", boundAt = 1L,
            targetFrame = frame to send)
        assertEquals(ScreenTargetPolicy.Level.DANGEROUS, ctx.target?.level)
        assertTrue("consequence taps must require a per-call decision", ctx.presetOnce)
        assertFalse("consequence taps must never receive a session grant", ctx.canDelegate)
    }
}
