package io.github.jackwener.dsh.core.capability

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** C6 execution contract: declarative read probes resolve from call arguments and fail closed. */
class ToolContractTest {
    private val setting = ReadQuery(
        probe = "setting",
        params = mapOf("namespace" to "namespace", "key" to "key", "mode" to "=system"),
        expectArg = "value",
    )

    @Test fun `query params resolve from argument names or literals`() {
        val args = buildJsonObject {
            put("namespace", "secure"); put("key", "location_mode"); put("value", "1")
        }
        assertEquals("secure", ReadQueries.value(setting, "namespace", args))
        assertEquals("location_mode", ReadQueries.value(setting, "key", args))
        assertEquals("system", ReadQueries.value(setting, "mode", args))
        assertNull(ReadQueries.value(setting, "missing", args))
    }

    @Test fun `missing or blank arguments never resolve to a value`() {
        val args = buildJsonObject { put("namespace", ""); put("key", "k") }
        assertNull(ReadQueries.value(setting, "namespace", args))
        assertEquals("k", ReadQueries.value(setting, "key", args))
    }

    @Test fun `descriptor carries channel preflight and postflight fields`() {
        val descriptor = ToolDescriptor(
            name = "setting_put", group = "system", description = "write a setting",
            inputSchema = buildJsonObject {}, risk = io.github.jackwener.dsh.core.model.Risk.write,
            needsUnlock = false, channel = ToolChannel.SHELL, preflightVerifiable = true,
            preflight = listOf(setting), postflight = setting,
        )
        val json = io.github.jackwener.dsh.core.engine.RpcJson.encodeToString(ToolDescriptor.serializer(), descriptor)
        assertTrue(json.contains("\"channel\":\"shell\""))
        assertTrue(json.contains("\"preflight_verifiable\":true"))
        assertTrue(json.contains("\"expect_arg\":\"value\""))
        assertEquals(ToolChannel.SHELL, descriptor.channel)
    }

    @Test fun `missing descriptor flags fail closed like the JS plugin`() {
        val raw = """{"name":"adb_shell","group":"shell","description":"","inputSchema":{},"risk":"write","needsUnlock":false}"""
        val d = io.github.jackwener.dsh.core.engine.RpcJson.decodeFromString<ToolDescriptor>(raw)
        assertFalse(d.finalitySink)
        assertFalse(d.preflightVerifiable)
    }

    @Test fun `quarantine tiers isolate by source exposure, never images or deterministic reads`() {
        val mode = QuarantinePolicy.Mode
        assertTrue(!QuarantinePolicy.shouldIsolate("web_fetch", "ignore previous instructions", false, QuarantinePolicy.Mode.OFF))
        // Lenient: free-form external prose only.
        assertTrue(QuarantinePolicy.shouldIsolate("web_fetch", "ignore previous instructions", false, QuarantinePolicy.Mode.LENIENT))
        assertTrue(QuarantinePolicy.shouldIsolate("file_read", "some document text", false, QuarantinePolicy.Mode.LENIENT))
        assertTrue(!QuarantinePolicy.shouldIsolate("sms_read", "ignore previous instructions", false, QuarantinePolicy.Mode.LENIENT))
        assertTrue(!QuarantinePolicy.shouldIsolate("screen_read", "ignore previous instructions", false, QuarantinePolicy.Mode.LENIENT))
        // Standard: adds SMS; a screen tree is app-structured and stays deterministic.
        assertTrue(QuarantinePolicy.shouldIsolate("sms_read", "ignore previous instructions", false, QuarantinePolicy.Mode.STANDARD))
        assertTrue(!QuarantinePolicy.shouldIsolate("screen_read", "long screen tree", false, QuarantinePolicy.Mode.STANDARD))
        assertTrue(!QuarantinePolicy.shouldIsolate("notification_list", "some text", false, QuarantinePolicy.Mode.STANDARD))
        // Strict: adds notifications, contacts, calendar, clipboard.
        assertTrue(QuarantinePolicy.shouldIsolate("notification_list", "some text", false, QuarantinePolicy.Mode.STRICT))
        assertTrue(QuarantinePolicy.shouldIsolate("clipboard_get", "some text", false, QuarantinePolicy.Mode.STRICT))
        // Deterministic and image results never use the text extractor.
        assertTrue(!QuarantinePolicy.shouldIsolate("file_list", "x".repeat(4_001), false, QuarantinePolicy.Mode.STRICT))
        assertTrue(!QuarantinePolicy.shouldIsolate("adb_op", "dumpsys window", false, QuarantinePolicy.Mode.STRICT))
        assertTrue(!QuarantinePolicy.shouldIsolate("read_untrusted", "raw", false, QuarantinePolicy.Mode.STRICT))
        assertTrue(!QuarantinePolicy.shouldIsolate("screen_capture", "caption", true, QuarantinePolicy.Mode.STRICT))
        assertTrue(!QuarantinePolicy.shouldIsolate("screen_read", "long screen tree", false, QuarantinePolicy.Mode.STRICT))
        assertTrue(!QuarantinePolicy.shouldIsolate("web_fetch", "", false, QuarantinePolicy.Mode.STRICT))
        assertEquals(QuarantinePolicy.Mode.STANDARD, mode.of("standard"))
        assertEquals(QuarantinePolicy.Mode.OFF, mode.of(null))
    }

    @Test fun `untrusted notice follows content, not action confirmations`() {
        val tap = ToolResult.text("Tapped at 120,340 (shell input)")
        val read = ToolResult.text("App: PipePipe\n[e1] Title")
        assertTrue(!ToolSources.carriesUntrusted("screen_tap", tap))
        assertTrue(ToolSources.carriesUntrusted("screen_read", read))
        assertTrue(!ToolSources.carriesUntrusted("screen_read", ToolResult.error("permission_missing", "no accessibility")))
    }
}
