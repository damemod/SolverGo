package io.github.jackwener.dsh.feature.automation

import io.github.jackwener.dsh.core.model.RuleAction
import io.github.jackwener.dsh.core.model.RuleSpec
import io.github.jackwener.dsh.core.model.Step
import io.github.jackwener.dsh.core.model.Trigger
import io.github.jackwener.dsh.core.trigger.ENGINE_ONLY_STEP_TOOLS
import io.github.jackwener.dsh.core.trigger.RuleSpecException
import io.github.jackwener.dsh.core.trigger.validateRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Presets are the manual editor's starting point; they must satisfy the same validation as AI rules. */
class RulePresetsTest {
    private val knownTools = RulePresets.all.flatMap { it.spec.allowedTools }.toSet()

    @Test fun `every preset passes rule validation`() {
        assertTrue(RulePresets.all.isNotEmpty())
        RulePresets.all.forEach { preset ->
            val normalized = validateRule(preset.spec, knownTools)
            assertEquals(preset.spec.name, normalized.name)
            assertEquals(preset.spec.trigger, normalized.trigger)
        }
    }

    @Test fun `every trigger kind maps back from its default trigger`() {
        RulePresets.Kind.entries.forEach { kind ->
            assertEquals(kind, RulePresets.kindOf(validateRule(
                RuleSpec("t", when (kind) {
                    RulePresets.Kind.TimeAt -> Trigger.Time(at = "08:30")
                    RulePresets.Kind.EveryMinutes -> Trigger.Time(everyMinutes = 60)
                    RulePresets.Kind.Wifi -> Trigger.Wifi(true)
                    RulePresets.Kind.Bluetooth -> Trigger.Bluetooth(true)
                    RulePresets.Kind.Power -> Trigger.Power(true)
                    RulePresets.Kind.BatteryLow -> Trigger.BatteryLow(15)
                    RulePresets.Kind.Headset -> Trigger.Headset(true)
                    RulePresets.Kind.Screen -> Trigger.Screen("unlock")
                    RulePresets.Kind.Notification -> Trigger.Notification(null, null)
                    RulePresets.Kind.AppOpened -> Trigger.AppOpened("com.tencent.mm")
                    RulePresets.Kind.Geofence -> Trigger.Geofence(31.2, 121.5)
                }, action = RuleAction.Agent("read-only check")),
                knownTools,
            ).trigger))
        }
    }

    @Test fun `manual editor cannot bypass engine-only step tools`() {
        val spec = RulePresets.all.first().spec.copy(action = RuleAction.Steps(listOf(Step(ENGINE_ONLY_STEP_TOOLS.first()))))
        val rejected = runCatching { validateRule(spec, knownTools + ENGINE_ONLY_STEP_TOOLS) }.exceptionOrNull()
        assertTrue(rejected is RuleSpecException)
    }
}
