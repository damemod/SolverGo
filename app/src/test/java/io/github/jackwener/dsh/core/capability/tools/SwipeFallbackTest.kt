package io.github.jackwener.dsh.core.capability.tools

import io.github.jackwener.dsh.core.capability.InvalidArgsException
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.platform.ShellResult
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** D-2: the shell fallback for swipe/scroll must match the accessibility geometry and cannot silently drift. */
class SwipeFallbackTest {
    @Test fun `input swipe argv carries display and all coordinates`() {
        assertEquals(
            listOf("input", "-d", "3", "swipe", "10", "20", "30", "40", "500"),
            SwipeFallback.argv(3, 10, 20, 30, 40, 500)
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

    @Test fun `scroll left drags rightward from left of center`() {
        assertArrayEquals(
            intArrayOf(200, 500, 800, 500),
            SwipeFallback.scrollPoints("left", 1000, 1000)
        )
    }

    @Test fun `invalid direction is rejected instead of falling back to left`() {
        for (bad in listOf("anything-else", "DOWN", "", " diagonal")) {
            try {
                SwipeFallback.scrollPoints(bad, 1000, 1000)
                fail("expected InvalidArgsException for '$bad'")
            } catch (e: InvalidArgsException) {
                assertTrue(e.message.orEmpty().contains("down, up, left, right"))
            }
        }
        try {
            SwipeFallback.validDirection(null)
            fail("expected InvalidArgsException for null")
        } catch (e: InvalidArgsException) {
            assertTrue(e.message.orEmpty().contains("down, up, left, right"))
        }
    }

    @Test fun `shell swipe success reports honest effect unknown`() {
        val r = SwipeFallback.result("swipe", "Swiped (shell input; no accessibility service, so the effect is unknown)",
            ShellResult(0, ""))
        assertTrue(r.ok)
        assertEquals("Swiped (shell input; no accessibility service, so the effect is unknown)",
            (r.content.single() as io.github.jackwener.dsh.core.capability.Content.Text).text)
    }

    @Test fun `shell swipe failure maps to ToolResult error with exit code and output`() {
        val r = SwipeFallback.result("swipe", "should not be returned", ShellResult(2, "Error: could not inject input\n"))
        assertFalse(r.ok)
        assertEquals("swipe_failed", r.errorCode)
        val message = r.errorMessage.orEmpty()
        assertTrue(message.contains("exit code 2"))
        assertTrue(message.contains("Error: could not inject input"))
        assertFalse(message.contains("cancelled"))
    }

    @Test fun `shell scroll failure truncates long output`() {
        val longOutput = "x".repeat(1200)
        val r = SwipeFallback.result("scroll", "should not be returned", ShellResult(1, longOutput))
        assertFalse(r.ok)
        assertEquals("scroll_failed", r.errorCode)
        val message = r.errorMessage.orEmpty()
        assertTrue(message.contains("scroll failed via shell input (exit code 1)"))
        assertTrue(message.contains("…"))
        assertTrue(message.length < 700)
    }
}
