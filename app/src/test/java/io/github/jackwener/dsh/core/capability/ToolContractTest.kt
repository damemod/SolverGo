package io.github.jackwener.dsh.core.capability

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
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
}
