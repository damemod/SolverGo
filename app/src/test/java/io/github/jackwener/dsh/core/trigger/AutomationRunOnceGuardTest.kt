package io.github.jackwener.dsh.core.trigger

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Source guards for FIX2 (fake dry run removed, real run-once added): the old entry must be gone
 * without dead references, old `skipped:dry_run` history rows must stay renderable, and the manual
 * run must share the real gate/run path instead of fabricating outcomes.
 */
class AutomationRunOnceGuardTest {
    private fun mainSources(): Sequence<File> = File("src/main/java").walkTopDown().filter { it.extension == "kt" }

    @Test fun `fake dry run entry and button are gone everywhere`() {
        mainSources().forEach { f ->
            val src = f.readText()
            assertFalse("${f.path}: dryRun entry must be removed", src.contains("fun dryRun("))
            assertFalse("${f.path}: rule_test_run button/desc must be removed", src.contains("R.string.rule_test_run"))
        }
    }

    @Test fun `old dry run rows stay renderable but cannot be created anymore`() {
        assertTrue("RuleOutcome.SKIPPED_DRY_RUN must remain for history data",
            File("src/main/java/io/github/jackwener/dsh/core/trigger/RuleOutcome.kt").readText().contains("SKIPPED_DRY_RUN"))
        val screen = File("src/main/java/io/github/jackwener/dsh/feature/automation/AutomationScreen.kt").readText()
        assertTrue("history rendering must keep mapping old rows", screen.contains("RuleOutcome.SKIPPED_DRY_RUN"))
        val hub = File("src/main/java/io/github/jackwener/dsh/core/trigger/TriggerHub.kt").readText()
        assertFalse("TriggerHub must never create dry_run rows anymore", hub.contains("SKIPPED_DRY_RUN"))
    }

    @Test fun `run-once dispatches a real manual event through the shared gate`() {
        val events = File("src/main/java/io/github/jackwener/dsh/core/trigger/TriggerEvents.kt").readText()
        assertTrue("manual trigger must be an explicit DeviceEvent", events.contains("data class Manual"))
        val hub = File("src/main/java/io/github/jackwener/dsh/core/trigger/TriggerHub.kt").readText()
        assertTrue("runOnce must reuse fire() (same gate + run path)", hub.contains("fire(entity, spec, DeviceEvent.Manual"))
    }

    @Test fun `strings - new keys in all locales, dead key gone, render key kept`() {
        for (dir in listOf("src/main/res/values", "src/main/res/values-en", "src/main/res/values-ru")) {
            val s = File("$dir/strings.xml").readText()
            assertTrue("$dir: rule_run_now missing", s.contains("rule_run_now\""))
            assertTrue("$dir: rule_run_now_desc missing", s.contains("rule_run_now_desc"))
            assertTrue("$dir: rule_run_blocked_title missing", s.contains("rule_run_blocked_title"))
            assertFalse("$dir: dead rule_test_run keys must be deleted", s.contains("rule_test_run\""))
            assertTrue("$dir: run_outcome_dry_run must stay for old history rows", s.contains("run_outcome_dry_run"))
        }
    }

    @Test fun `editor check stays a static check, never a run`() {
        val form = File("src/main/java/io/github/jackwener/dsh/feature/automation/RuleSpecForm.kt").readText()
        assertTrue("static preview logic must be kept", form.contains("RulePreview"))
        assertFalse("editor must not execute anything", form.contains("runOnce") || form.contains("hub.run"))
    }
}
