package io.github.jackwener.dsh.core.trigger

import io.github.jackwener.dsh.core.model.Condition
import io.github.jackwener.dsh.core.model.RuleAction
import io.github.jackwener.dsh.core.model.RuleSpec
import io.github.jackwener.dsh.core.model.Step
import io.github.jackwener.dsh.core.model.Trigger
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class RuleValidationTest {
    private val tools = setOf("sound_mode", "media_control")
    private fun steps(vararg t: String) = RuleAction.Steps(t.map { Step(it) })

    @Test fun normalizesLenientTimesAndAddsStepTools() {
        val spec = validateRule(RuleSpec("m", Trigger.Time(at = "7:30", days = listOf(1, 5)),
            listOf(Condition.TimeRange("9:00", "18:05")), steps("sound_mode")), tools)
        assertEquals("07:30", (spec.trigger as Trigger.Time).at)
        assertEquals(Condition.TimeRange("09:00", "18:05"), spec.conditions[0])
        assertEquals(listOf("sound_mode"), spec.allowedTools)
    }

    @Test fun rejectsBadSpecsWithEveryProblem() {
        try {
            validateRule(RuleSpec("", Trigger.Time(at = "24:00", days = listOf(0, 8)), listOf(Condition.TimeRange("7点", "9:00")), steps("nope")), tools)
            fail("expected RuleSpecException")
        } catch (e: RuleSpecException) {
            val all = e.problems.joinToString("\n")
            listOf("name", "trigger.at", "days", "time_range.from", "nope").forEach { assertTrue("missing '$it' in $all", it in all) }
        }
    }

    @Test fun rejectsScreenEventAndShortIntervals() {
        listOf(
            RuleSpec("a", Trigger.Screen("unlocked"), action = RuleAction.Agent("x")),
            RuleSpec("b", Trigger.Time(everyMinutes = 0), action = RuleAction.Agent("x")),
            RuleSpec("d", Trigger.Screen("on"), action = RuleAction.Agent("x"), cooldownSeconds = -1),
            RuleSpec("e", Trigger.Screen("on"), action = RuleAction.Agent("x"), dailyLimit = -1),
            RuleSpec("c", Trigger.Time(), action = RuleAction.Agent("x")),
        ).forEach { s -> try { validateRule(s, tools); fail("accepted ${s.name}") } catch (_: RuleSpecException) {} }
    }

    @Test fun limitsDefaultToTheOldFixedValues() {
        // A rule stored before #93 has neither field.
        val old = io.github.jackwener.dsh.core.engine.RpcJson.decodeFromString(RuleSpec.serializer(),
            """{"name":"n","trigger":{"type":"time","everyMinutes":30},"action":{"type":"agent","prompt":"p"}}""")
        assertEquals(60, old.cooldownSeconds)
        assertEquals(50, old.dailyLimit)
        val fast = validateRule(RuleSpec("bot", Trigger.Notification("com.tencent.mobileqq"), action = RuleAction.Agent("reply"), cooldownSeconds = 1, dailyLimit = 0), tools)
        assertEquals(1, fast.cooldownSeconds)
        validateRule(RuleSpec("poll", Trigger.Time(everyMinutes = 1), action = RuleAction.Agent("x")), tools)
    }

    @Test fun parserNeverThrows() {
        assertNull(RuleTime.parse("7点"))
        assertNull(RuleTime.parse("24:00"))
        assertEquals("23:59", RuleTime.parse("23:59")?.let(RuleTime::format))
        assertEquals("08:05", RuleTime.parse("8：05")?.let(RuleTime::format))
    }

    @Test fun adbShellIsNeverADirectStep() {
        val withAdb = tools + "adb_shell"
        try {
            validateRule(RuleSpec("x", Trigger.Time(at = "07:00"), emptyList(), steps("adb_shell")), withAdb)
            fail("accepted adb_shell as a step")
        } catch (e: RuleSpecException) {
            assertTrue(e.problems.toString(), e.problems.any { "adb_shell cannot be a direct step" in it })
        }
        // As a tool an agent action may use, it is fine (the engine checks each command).
        val agent = validateRule(RuleSpec("y", Trigger.Time(at = "07:00"), emptyList(), RuleAction.Agent("check battery"), listOf("adb_shell")), withAdb)
        assertEquals(listOf("adb_shell"), agent.allowedTools)
    }

    @Test fun blockedUnattendedToolsAreRejectedEvenInWhitelist() {
        try {
            validateRule(
                RuleSpec("danger", Trigger.Time(at = "07:00"), emptyList(), RuleAction.Agent("x"), listOf("setting_put")),
                tools, blockedTools = setOf("setting_put"),
            )
            fail("accepted a blocked unattended tool")
        } catch (e: RuleSpecException) {
            assertTrue(e.problems.toString(), e.problems.any { "setting_put cannot run unattended" in it })
        }
        try {
            validateRule(
                RuleSpec("mint", Trigger.Time(at = "07:00"), emptyList(), steps("sound_mode")),
                tools, blockedTools = setOf("sound_mode"),
            )
            fail("accepted a blocked direct step")
        } catch (e: RuleSpecException) {
            assertTrue(e.problems.toString(), e.problems.any { "sound_mode cannot run unattended" in it })
        }
    }

    @Test fun `invalid direct step shapes are rejected before save`() {
        val withTools = tools + setOf("file_move", "adb_op", "file_delete_confirm")
        fun fails(step: Step, needle: String) {
            try {
                validateRule(RuleSpec("s", Trigger.Time(at = "07:00"), emptyList(), RuleAction.Steps(listOf(step))), withTools)
                fail("accepted $step")
            } catch (e: RuleSpecException) {
                assertTrue(e.problems.toString(), e.problems.any { needle in it })
            }
        }
        fails(Step("file_move", buildJsonObject { }), "items")
        fails(Step("adb_op", buildJsonObject { put("op", "NOT_AN_OP") }), "valid \"op\"")
        fails(Step("file_delete_confirm", buildJsonObject { put("token", "t") }), "fresh token")
        // Valid shapes pass.
        validateRule(RuleSpec("ok", Trigger.Time(at = "07:00"), emptyList(), RuleAction.Steps(listOf(
            Step("file_move", buildJsonObject {
                put("items", kotlinx.serialization.json.buildJsonArray {
                    add(buildJsonObject { put("from", "/a"); put("to", "/b") })
                })
            }),
            Step("adb_op", buildJsonObject { put("op", "UI_DUMP") }),
        ))), withTools)
    }

    @Test fun `overlapping triggers produce non-blocking conflict warnings`() {
        val spec = RuleSpec("mine", Trigger.Time(at = "7:30", days = listOf(1, 2)), action = RuleAction.Agent("x"))
        val saved = listOf(
            1L to RuleSpec("morning", Trigger.Time(at = "07:30", days = listOf(2, 3)), action = RuleAction.Agent("y")),
            2L to RuleSpec("weekend", Trigger.Time(at = "07:30", days = listOf(6, 7)), action = RuleAction.Agent("z")),
            3L to RuleSpec("screen", Trigger.Screen("on"), action = RuleAction.Agent("w")),
        )
        val conflicts = ruleConflicts(spec, saved)
        assertEquals(listOf(1L), conflicts.map { it.ruleId })
        assertEquals("morning", conflicts.single().name)
        assertTrue(ruleConflicts(spec, saved, excludeId = 1L).isEmpty())
        // Empty days means every day and overlaps any time rule at the same minute.
        val everyDay = RuleSpec("daily", Trigger.Time(at = "07:30"), action = RuleAction.Agent("d"))
        assertEquals(listOf(1L, 2L), ruleConflicts(everyDay, saved).map { it.ruleId })
    }
}
