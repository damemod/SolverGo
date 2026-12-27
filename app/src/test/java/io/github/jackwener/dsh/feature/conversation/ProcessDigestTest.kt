package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.ToolState
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.session.TurnStatus
import io.github.jackwener.dsh.core.session.Usage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit capsules on a folded turn must count steps, outcomes and risk from the turn alone. */
class ProcessDigestTest {
    private fun turn(blocks: List<Block>, error: io.github.jackwener.dsh.core.session.TurnError? = null) =
        Turn("t1", 1, null, blocks, 0L, 100L, TurnStatus.Completed, error, Usage())

    private fun tool(key: String, state: ToolState = ToolState.Done) = Block.Tool(
        key = key, callId = key, name = "file_read", arguments = "{}", args = null,
        state = state, result = null, error = null, meta = null, startTime = 1L, endTime = 2L,
    )

    @Test fun `counts steps and outcomes without duplicating the final answer`() {
        val t = turn(listOf(
            Block.Reasoning("r1", "think"),
            tool("a"), tool("b"),
            Block.Text("reply", "Done", interrupted = false),
        ))
        val d = ProcessDigest.of(t, listOf(tool("a")))
        assertEquals(3, d.steps)
        assertEquals(1, d.results)
        assertEquals(0, d.alerts)
        assertFalse(d.risky)
    }

    @Test fun `refused and failed tools keep the folded turn visibly risky`() {
        val t = turn(listOf(tool("a"), tool("b", ToolState.Rejected), tool("c", ToolState.Error)))
        val d = ProcessDigest.of(t, emptyList())
        assertEquals(2, d.alerts)
        assertTrue(d.risky)
    }

    @Test fun `conclusion strips markdown and invisible characters and stays bounded`() {
        val t = turn(listOf(Block.Text("x1", "## 已完成\u200B整理与归档\n细节省略", interrupted = false)))
        assertEquals("已完成整理与归档", ProcessDigest.conclusion(t))
        val long = turn(listOf(Block.Text("x2", "甲".repeat(80), interrupted = false)))
        assertEquals(56, ProcessDigest.conclusion(long)!!.length)
    }

    @Test fun `error guidance maps known failures and stays silent on unknown ones`() {
        assertEquals(io.github.jackwener.dsh.R.string.err_hint_rate, ErrorGuidance.hintOf("coordinate_rate_limit"))
        assertEquals(io.github.jackwener.dsh.R.string.err_hint_denied, ErrorGuidance.hintOf("finality sink mismatch"))
        assertEquals(null, ErrorGuidance.hintOf("some unexpected internal error"))
    }
}
