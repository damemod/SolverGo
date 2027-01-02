package io.github.jackwener.dsh.core.trigger

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「立即运行一次」blockers (FIX2): the pure gate behind the rule screen's run-once entry. Every
 * blocker maps to one honest reason shown to the user; when blocked, nothing must be recorded and
 * no action called — the blockers themselves are pure, the caller decides.
 */
class RunBlockersTest {
    private fun clean(
        enabled: Boolean = true, paused: Boolean = false, shadowMode: Boolean = false, observe: Boolean = false,
        dailyLimit: Int = 0, runsInLastDay: Int = 0, conditionsHold: Boolean = true,
        missingPrerequisites: List<String> = emptyList(), ruleRunning: Boolean = false,
    ) = computeRunBlockers(enabled, paused, shadowMode, observe, dailyLimit, runsInLastDay, conditionsHold, missingPrerequisites, ruleRunning)

    @Test fun `clean enabled rule has no blockers`() {
        assertTrue(clean().isEmpty())
    }

    @Test fun `each broken condition maps to its own blocker`() {
        assertEquals(listOf(RunBlocker.Disabled), clean(enabled = false))
        assertEquals(listOf(RunBlocker.Paused), clean(paused = true))
        assertEquals(listOf(RunBlocker.Shadow), clean(shadowMode = true))
        assertEquals(listOf(RunBlocker.Observe), clean(observe = true))
        assertEquals(listOf(RunBlocker.Conditions), clean(conditionsHold = false))
        assertEquals(listOf(RunBlocker.Running), clean(ruleRunning = true))
    }

    @Test fun `daily limit blocks only when a limit is set and reached`() {
        assertEquals(listOf(RunBlocker.DailyLimit), clean(dailyLimit = 5, runsInLastDay = 5))
        assertEquals(listOf(RunBlocker.DailyLimit), clean(dailyLimit = 5, runsInLastDay = 9))
        assertTrue(clean(dailyLimit = 5, runsInLastDay = 4).isEmpty())
        // 0 = unlimited: yesterday's runs never block.
        assertTrue(clean(dailyLimit = 0, runsInLastDay = 999).isEmpty())
    }

    @Test fun `missing prerequisites carry the concrete list for the reason text`() {
        val blockers = clean(missingPrerequisites = listOf("Notification access"))
        assertEquals(listOf(RunBlocker.MissingPrereq(listOf("Notification access"))), blockers)
    }

    @Test fun `all blockers are listed together, in a stable order`() {
        val blockers = clean(enabled = false, paused = true, conditionsHold = false, ruleRunning = true)
        assertEquals(listOf(RunBlocker.Disabled, RunBlocker.Paused, RunBlocker.Conditions, RunBlocker.Running), blockers)
    }
}
