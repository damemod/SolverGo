package io.github.jackwener.dsh.service

import io.github.jackwener.dsh.core.session.RowStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** #39: a ball / capsule / ongoing-notification tap during a background run opens that run in the compact panel, never a new conversation or the full app. */
class TapTargetTest {
    @Test fun `ball tap while a task runs opens the running conversation in the quick panel`() {
        val st = mapOf("old" to RowStatus.Idle, "run" to RowStatus.Running)
        assertEquals(TapTarget("run"), TapTargets.ball(st, focused = "run"))
        // The capsule may not have caught up yet: the running one is found anyway.
        assertEquals(TapTarget("run"), TapTargets.ball(st, focused = null))
    }

    @Test fun `waiting for the user beats running and a subagent counts for its root`() {
        val st = mapOf("a" to RowStatus.Running, "b" to RowStatus.Idle, "b/sub" to RowStatus.Approval)
        assertEquals(TapTarget("b"), TapTargets.ball(st, focused = "a"))
    }

    @Test fun `nothing running keeps the plain summon`() {
        assertEquals(TapTarget(null), TapTargets.ball(emptyMap(), null))
        assertEquals(TapTarget(null), TapTargets.ball(mapOf("a" to RowStatus.Idle), "a"))
    }

    @Test fun `capsule opens the conversation it speaks for in the panel, even just ended`() {
        assertEquals(TapTarget("done"), TapTargets.capsule("done"))
    }

    @Test fun `ongoing notification resolves the running conversation at tap time`() {
        assertEquals("run", TapTargets.running(mapOf("a" to RowStatus.Idle, "run" to RowStatus.Running)))
        assertEquals("q", TapTargets.running(mapOf("run" to RowStatus.Running, "q" to RowStatus.Question)))
        assertNull(TapTargets.running(mapOf("a" to RowStatus.Idle)))
    }
}
