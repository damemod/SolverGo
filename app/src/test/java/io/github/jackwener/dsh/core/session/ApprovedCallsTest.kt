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

    /** B02 P-A1-09: display-only filter for the grants sheet; matching semantics stay untouched. */
    @Test fun `displayable filters expired and version-mismatched rules for display only`() {
        val now = 1_000_000L
        val fresh = ApprovedCalls.of(ctx(), "app.a", appVersion = 7)!!.copy(lastAt = now - 10)
        val expired = fresh.copy(argsDigest = "expired", lastAt = now - ApprovedCalls.TTL_MS - 1)
        val oldVersion = fresh.copy(argsDigest = "oldver", appVersion = 6)
        val shown = ApprovedCalls.displayable(listOf(fresh, expired, oldVersion), now = now, appVersion = 7)
        assertEquals(listOf(fresh), shown)
        // Filtering is display-only: matching still honors/expiry-checks the full list itself.
        assertTrue(ApprovedCalls.matches(listOf(fresh, expired, oldVersion), ctx(), "app.a", now = now, appVersion = 7))
        assertFalse(ApprovedCalls.matches(listOf(fresh, expired, oldVersion), ctx(), "app.a", now = now, appVersion = 6))
    }

    /** Same exact call ratified in two foreground apps must coexist as two revocable rows. */
    @Test fun `same call in different foreground apps coexists and is revocable separately`() {
        val base = ApprovedCalls.of(ctx(), "app.a")!!
        val other = base.copy(foreground = "app.b", argsDigest = "d") // same tool/digests, other app
        val list = ApprovedCalls.add(ApprovedCalls.add(emptyList(), base), other)
        assertEquals(2, list.size)
        assertEquals(setOf("app.a", "app.b"), list.map { it.foreground }.toSet())
        // Distinct display keys (the sheet's LazyColumn key includes foreground).
        val keys = list.map { it.tool + "\u0000" + it.argsDigest + "\u0000" + it.intentDigest + "\u0000" + (it.foreground ?: "") }
        assertEquals(2, keys.toSet().size)
        // Revoking one app keeps the other's rule.
        val afterRevoke = list.filterNot { it.foreground == "app.a" }
        assertTrue(ApprovedCalls.matches(afterRevoke, ctx(), "app.b"))
        assertFalse(ApprovedCalls.matches(afterRevoke, ctx(), "app.a"))
    }
}
