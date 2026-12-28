package io.github.jackwener.dsh.core.feedback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The quiet-by-construction rules of the feedback tones: a per-cue gap and a burst backoff. */
class FeedbackPolicyTest {
    @Test fun `a cue that never played is allowed at once`() {
        assertTrue(Feedback.allow(400L, 10_000L, 0L))
    }

    @Test fun `the same cue waits out its gap`() {
        assertFalse(Feedback.allow(400L, 10_300L, 10_000L))
        assertTrue(Feedback.allow(400L, 10_400L, 10_000L))
    }

    @Test fun `a repeated cue backs off inside a burst and caps at four times`() {
        val base = 1_200L
        assertEquals(base, Feedback.gapFor(base, 0))
        assertEquals(base * 2, Feedback.gapFor(base, 1))
        assertEquals(base * 4, Feedback.gapFor(base, 2))
        assertEquals(base * 4, Feedback.gapFor(base, 7))
    }
}
