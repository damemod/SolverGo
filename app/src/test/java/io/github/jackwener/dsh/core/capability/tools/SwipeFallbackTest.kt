package io.github.jackwener.dsh.core.capability.tools

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

/** D-2: the shell fallback for swipe/scroll must match the accessibility geometry and cannot silently drift. */
class SwipeFallbackTest {
    @Test fun `input swipe command carries display and all coordinates`() {
        assertEquals(
            "input -d 3 swipe 10 20 30 40 500",
            SwipeFallback.command(3, 10, 20, 30, 40, 500)
        )
    }

    @Test fun `scroll down drags upward from below center`() {
        assertArrayEquals(
            intArrayOf(500, 800, 500, 200),
            SwipeFallback.scrollPoints("down", 1000, 1000)
        )
    }

    @Test fun `scroll up drags downward from above center`() {
        assertArrayEquals(
            intArrayOf(500, 200, 500, 800),
            SwipeFallback.scrollPoints("up", 1000, 1000)
        )
    }

    @Test fun `scroll right drags leftward from right of center`() {
        assertArrayEquals(
            intArrayOf(800, 500, 200, 500),
            SwipeFallback.scrollPoints("right", 1000, 1000)
        )
    }

    @Test fun `scroll left drags rightward from left of center and unknown falls back to left`() {
        val left = intArrayOf(200, 500, 800, 500)
        assertArrayEquals(left, SwipeFallback.scrollPoints("left", 1000, 1000))
        assertArrayEquals(left, SwipeFallback.scrollPoints("anything-else", 1000, 1000))
    }
}
