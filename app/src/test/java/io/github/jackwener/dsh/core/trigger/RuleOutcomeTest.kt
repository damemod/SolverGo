package io.github.jackwener.dsh.core.trigger

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleOutcomeTest {
    @Test fun skippedOutcomesAreRecognisedButRealRunsAreNot() {
        assertTrue(RuleOutcome.isSkipped(RuleOutcome.SKIPPED_PAUSED))
        assertTrue(RuleOutcome.isSkipped(RuleOutcome.SKIPPED_DAILY_LIMIT))
        assertTrue(RuleOutcome.isSkipped("skipped:cooldown"))
        assertFalse(RuleOutcome.isSkipped("ok"))
        assertFalse(RuleOutcome.isSkipped("started"))
        assertFalse(RuleOutcome.isSkipped("shadow"))
        assertFalse(RuleOutcome.isSkipped("observe"))
    }
}
