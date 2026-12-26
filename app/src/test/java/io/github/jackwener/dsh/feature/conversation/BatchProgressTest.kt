package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.ToolState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** F-12: folded batch progress must stay accurate across live, done and failed calls. */
class BatchProgressTest {
    private fun tool(state: ToolState) = Block.Tool(
        key = "k", callId = "c", name = "file_read", arguments = "{}", args = null,
        state = state, result = null, error = null, meta = null, startTime = 1L, endTime = 2L,
    )

    @Test fun `settled progress and alerts from mixed tool states`() {
        val p = BatchProgress.of(listOf(
            tool(ToolState.Done), tool(ToolState.Done), tool(ToolState.Error), tool(ToolState.Running),
        ))
        assertEquals(4, p.total)
        assertEquals(2, p.done)
        assertEquals(1, p.alerts)
        assertEquals(1, p.running)
        assertEquals(3, p.settled)
        assertFalse(p.complete)
    }

    @Test fun `only an all-done batch is complete`() {
        assertTrue(BatchProgress.of(listOf(tool(ToolState.Done), tool(ToolState.Done))).complete)
        assertFalse(BatchProgress.of(listOf(tool(ToolState.Done), tool(ToolState.Rejected))).complete)
    }
}
