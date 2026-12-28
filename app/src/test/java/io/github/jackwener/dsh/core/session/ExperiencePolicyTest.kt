package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.capability.ToolDescriptor
import io.github.jackwener.dsh.core.data.MemoryEntry
import io.github.jackwener.dsh.core.data.MemoryKind
import io.github.jackwener.dsh.core.model.Risk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Experience can advise and bind exact calls, but never widen a gate or bypass a context. */
class ExperiencePolicyTest {
    private fun ctx(risk: Risk = Risk.read, outward: Boolean = false, untrusted: Boolean = false,
                    onceOnly: Boolean = false, canDelegate: Boolean = true,
                    argsDigest: String = "dig"): ApprovalContext {
        val descriptor = ToolDescriptor(
            name = "file_read", group = "file", description = "read",
            inputSchema = io.github.jackwener.dsh.core.engine.RpcJson.parseToJsonElement("{}") as kotlinx.serialization.json.JsonObject,
            risk = risk, needsUnlock = false, finalitySink = true, preflightVerifiable = true,
        )
        val built = ApprovalContext.build(
            tool = "file_read", args = "{}", descriptor = descriptor, outward = outward,
            scope = ScopeKey("file_read", "x"), untrusted = untrusted, fullCapability = true,
            dispatchedArgsDigest = argsDigest, boundAt = 1L,
        )
        return built.copy(onceOnly = onceOnly, canDelegate = canDelegate && built.canDelegate)
    }

    @Test fun `ratified rule never matches without the same foreground app`() {
        val c = ctx()
        val rules = listOf(ApprovedCall("file_read", "dig", c.intent.digest(), "app.a",  lastAt = 1_000_000L))
        assertTrue(ApprovedCalls.matches(rules, c, "app.a", 1_000_000L))
        assertFalse(ApprovedCalls.matches(rules, c, "app.b", 1_000_000L))
        assertFalse(ApprovedCalls.matches(rules, c, null, 1_000_000L))
    }

    @Test fun `untrusted content after ratification suspends auto-allow`() {
        val c = ctx()
        val rules = listOf(ApprovedCall("file_read", "dig", c.intent.digest(), "app.a",  lastAt = 1_000_000L))
        assertTrue(ApprovedCalls.matches(rules, c, "app.a", 1_000_000L))
        assertFalse(ApprovedCalls.matches(rules, ctx(untrusted = true), "app.a", 1_000_000L))
    }

    @Test fun `expired rules do not auto-allow`() {
        val c = ctx()
        val rules = listOf(ApprovedCall("file_read", "dig", c.intent.digest(), "app.a",  lastAt = 0L))
        assertFalse(ApprovedCalls.matches(rules, c, "app.a", ApprovedCalls.TTL_MS + 1))
    }

    @Test fun `deny beats allow and memory never authorizes`() {
        val c = ctx(risk = Risk.write)
        val denied = ApprovedCalls.recordDeny(
            listOf(ApprovedCall("file_read", "dig", c.intent.digest(), "app.a",  lastAt = 1L)), c, "app.a", 2L)
        assertFalse(ApprovedCalls.matches(denied, c, "app.a", 2L))
        val memories = listOf(MemoryEntry("deny:file_read:dig:app.a", "不需要写这里", MemoryKind.Episode,
            source = "confirmed", outcome = "denied"))
        assertEquals("不需要写这里", ExperiencePolicy.denialHint(memories, "file_read", "app.a"))
        assertFalse(ApprovedCalls.matches(denied + listOf(ApprovedCall("file_read", "dig", c.intent.digest(), "app.b",  lastAt = 2L)), c, "app.a", 2L))
    }
}
