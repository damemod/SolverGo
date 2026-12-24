package io.github.jackwener.dsh.feature.conversation

import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure position math for the turn scrubber. */
class TurnScrubberMathTest {
    @Test fun `tap at rail fraction maps to a turn index`() {
        assertEquals(0, TurnScrubberMath.indexAt(0f, 5))
        assertEquals(5, TurnScrubberMath.indexAt(1f, 6))
        assertEquals(2, TurnScrubberMath.indexAt(0.5f, 5))
        assertEquals(0, TurnScrubberMath.indexAt(-1f, 3))
        assertEquals(2, TurnScrubberMath.indexAt(2f, 3))
        assertEquals(0, TurnScrubberMath.indexAt(0.5f, 1))
    }

    @Test fun `turn index maps back to its rail fraction`() {
        assertEquals(0f, TurnScrubberMath.fractionOf(0, 5), 0.001f)
        assertEquals(0.5f, TurnScrubberMath.fractionOf(2, 5), 0.001f)
        assertEquals(1f, TurnScrubberMath.fractionOf(4, 5), 0.001f)
        assertEquals(1f, TurnScrubberMath.fractionOf(99, 5), 0.001f)
        assertEquals(0f, TurnScrubberMath.fractionOf(3, 1), 0.001f)
    }
}
