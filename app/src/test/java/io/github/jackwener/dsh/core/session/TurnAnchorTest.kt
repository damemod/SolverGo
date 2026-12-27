package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Audit-to-trajectory jumps resolve a timestamp to the turn that was active then. */
class TurnAnchorTest {
    private fun turn(seq: Long, start: Long, end: Long?) = Turn(
        key = "t$seq", number = seq.toInt(), user = UserMsg(seq, start, "hi", 0, 0),
        blocks = listOf(Block.Text("x$seq", "reply", interrupted = false)),
        startTime = start, endTime = end, status = TurnStatus.Completed,
        error = null, usage = Usage(),
    )

    @Test fun `resolves the turn covering the timestamp`() {
        val c = Conversation(listOf(turn(1, 100, 200), turn(2, 300, 400)))
        assertEquals(1L, c.turnSeqAt(150))
        assertEquals(2L, c.turnSeqAt(350))
    }

    @Test fun `falls back to nearest start when the gap is outside every turn`() {
        val c = Conversation(listOf(turn(7, 100, 200), turn(8, 300, 400)))
        assertEquals(8L, c.turnSeqAt(250))
        assertEquals(8L, c.turnSeqAt(900))
        assertNull(Conversation().turnSeqAt(100))
    }
}
