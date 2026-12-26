package io.github.jackwener.dsh.core.trigger

import io.github.jackwener.dsh.core.capability.ToolDescriptor
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.RuleAction
import io.github.jackwener.dsh.core.model.RuleSpec
import io.github.jackwener.dsh.core.model.Step
import io.github.jackwener.dsh.core.model.Trigger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleImpactTest {
    private fun desc(name: String, risk: Risk) = ToolDescriptor(
        name = name, group = "test", description = "test", inputSchema = JsonObject(emptyMap()),
        risk = risk, needsUnlock = false, finalitySink = true, preflightVerifiable = true,
    )

    @Test fun `reports write and blocked unattended tools from the runtime descriptors`() {
        val spec = RuleSpec(
            name = "r", trigger = Trigger.Screen("on"), action = RuleAction.Steps(listOf(Step("file_write"), Step("file_delete"))),
        )
        val impact = analyzeRuleImpact(spec, mapOf("file_write" to desc("file_write", Risk.write), "file_delete" to desc("file_delete", Risk.dangerous)))
        assertEquals(listOf("file_write", "file_delete"), impact.tools.map { it.name })
        assertFalse(impact.tools[0].alwaysAsks)
        assertTrue(impact.tools[1].alwaysAsks)
    }

    @Test fun `step arguments expose literal paths and packages as scopes`() {
        val spec = RuleSpec(
            name = "r", trigger = Trigger.Screen("on"),
            action = RuleAction.Steps(listOf(
                Step("file_write", buildJsonObject { put("path", "/sdcard/notes.txt"); put("content", "x") }),
                Step("app_launch", buildJsonObject { put("package", "com.example.app") }),
            )),
        )
        val impact = analyzeRuleImpact(spec, mapOf(
            "file_write" to desc("file_write", Risk.write),
            "app_launch" to desc("app_launch", Risk.read),
        ))
        assertEquals(listOf("/sdcard/notes.txt"), impact.tools.first { it.name == "file_write" }.scopes)
        assertEquals(listOf("com.example.app"), impact.tools.first { it.name == "app_launch" }.scopes)
    }
}
