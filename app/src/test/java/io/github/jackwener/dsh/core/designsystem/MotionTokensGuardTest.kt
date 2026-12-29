package io.github.jackwener.dsh.core.designsystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Deterministic guards for the motion budget (§16.4 / AD-47): no literal tween, every loop snap-safe. */
class MotionTokensGuardTest {
    private val root = File("src/main/java/io/github/jackwener/dsh")

    @Test
    fun noHardcodedTweenDurations() {
        val offending = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { Regex("""tween\(\s*\d+""").containsMatchIn(it.readText()) }
            .map { it.path }.toList()
        assertTrue("Duration literals must go through DshMotion: $offending", offending.isEmpty())
    }

    @Test
    fun everyInfiniteLoopHasReducedMotionGuard() {
        val unguarded = root.walkTopDown().filter { it.isFile && it.extension == "kt" }
            .filter { it.readText().contains("infiniteRepeatable(") && !it.readText().contains("LocalReducedMotion.current") }
            .map { it.path }.toList()
        assertTrue("Unbounded loops must honor LocalReducedMotion: $unguarded", unguarded.isEmpty())
    }

    @Test
    fun motionBudgetHasBoundedDensities() {
        assertEquals(0, DshMotion.instant)
        assertEquals(90, DshMotion.micro)
        assertEquals(140, DshMotion.exit)
        assertEquals(160, DshMotion.enter)
        assertEquals(200, DshMotion.standard)
        assertEquals(280, DshMotion.emphasized)
        assertTrue(DshMotion.loop <= 1500)
        assertTrue(DshMotion.bob <= 800)
        assertTrue(DshMotion.loop > DshMotion.emphasized)
    }

    @Test
    fun cueSetStaysBounded() {
        assertEquals(
            listOf("Send", "Start", "Step", "Done", "Error", "Ask"),
            io.github.jackwener.dsh.core.feedback.Feedback.Cue.entries.map { it.name },
        )
    }
}
