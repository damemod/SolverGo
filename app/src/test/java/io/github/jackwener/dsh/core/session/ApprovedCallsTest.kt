package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.capability.ToolDescriptor
import io.github.jackwener.dsh.core.model.Risk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ratified calls must remain bound to one exact call shape and never widen a gate. */
class ApprovedCallsTest {
    private fun ctx(tool: String = "file_read", args: String? = """{"path":"/sdcard/a.txt"}""",
                    outward: Boolean = false, untrusted: Boolean = false, digest: String? = "d") =
        ApprovalContext.build(tool, args, ToolDescriptor(
            name = tool, group = "file", description = "test",
            inputSchema = io.github.jackwener.dsh.core.engine.RpcJson.parseToJsonElement("{}") as kotlinx.serialization.json.JsonObject,
            risk = if (tool == "file_delete") Risk.dangerous else Risk.read,
            needsUnlock = false, finalitySink = true, preflightVerifiable = true,
        ), outward = outward, scope = ScopeKey(tool),
            untrusted = untrusted, fullCapability = false, dispatchedArgsDigest = digest, boundAt = 1L)

    @Test fun `eligible only for delegable non-outward calls with both digests`() {
        val call = ApprovedCalls.of(ctx(), "app.a", appVersion = 7)
        assertTrue(call != null)
        assertEquals("d", call!!.argsDigest)
        assertEquals("app.a", call.foreground)
        assertEquals(ctx().localArgsDigest, call.localArgsDigest)
        assertEquals(7, call.appVersion)
        assertFalse(ApprovedCalls.eligible(ctx(outward = true)))
        assertFalse(ApprovedCalls.eligible(ctx(untrusted = true)))
        assertFalse(ApprovedCalls.eligible(ctx(digest = null)))
        assertFalse(ApprovedCalls.eligible(ctx(args = null)))
        assertFalse(ApprovedCalls.eligible(ctx(tool = "file_delete")))
    }

    @Test fun `matches requires exact tool and both digests`() {
        val call = ApprovedCalls.of(ctx(), "app.a", appVersion = 7)!!
        assertTrue(ApprovedCalls.matches(listOf(call), ctx(), "app.a", appVersion = 7))
        assertFalse(ApprovedCalls.matches(listOf(call), ctx(tool = "file_write"), "app.a", appVersion = 7))
        assertFalse(ApprovedCalls.matches(listOf(call), ctx(digest = "other"), "app.a", appVersion = 7))
        val changedIntent = ApprovalIntent.project("file_read", """{"path":"/sdcard/b.txt"}""")
        val changed = ctx().copy(
            intent = changedIntent,
            consent = ctx().consent.copy(displayedIntentDigest = changedIntent.digest()),
        )
        assertFalse(ApprovedCalls.matches(listOf(call), changed, "app.a", appVersion = 7))
        // Same engine digest but different app-local arguments is still not the ratified call.
        val localChanged = ctx(args = """{"path":"/sdcard/c.txt"}""", digest = "d")
        assertFalse(ApprovedCalls.matches(listOf(call), localChanged, "app.a", appVersion = 7))
        // An app update invalidates exact rules.
        assertFalse(ApprovedCalls.matches(listOf(call), ctx(), "app.a", appVersion = 8))
        assertFalse(ApprovedCalls.matches(listOf(call), ctx(), null, appVersion = 7))
    }

    @Test fun `add deduplicates and caps`() {
        val call = ApprovedCalls.of(ctx(), "app.a")!!
        assertEquals(1, ApprovedCalls.add(listOf(call), call).size)
        var list = emptyList<ApprovedCall>()
        repeat(ApprovedCalls.MAX + 5) { i -> list = ApprovedCalls.add(list, call.copy(argsDigest = "d$i")) }
        assertEquals(ApprovedCalls.MAX, list.size)
        assertEquals("d${ApprovedCalls.MAX + 4}", list.first().argsDigest)
    }

    @Test fun `prune drops expired rules`() {
        val call = ApprovedCalls.of(ctx(), "app.a")!!
        val now = 1_000_000L + ApprovedCalls.TTL_MS
        val stale = call.copy(lastAt = 10L)
        val fresh = call.copy(lastAt = 1_000_000L)
        val kept = ApprovedCalls.prune(listOf(stale, fresh), now = now)
        assertEquals(listOf(fresh), kept)
    }
}
