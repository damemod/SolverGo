package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.RowStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class SubagentStatusTest {
    @Test fun `keeps only descendants of the current session and strips its prefix`() {
        val all = mapOf(
            "a" to RowStatus.Running,
            "a/child-2" to RowStatus.Idle,
            "a/child-1" to RowStatus.Approval,
            "a/child-1/grandchild" to RowStatus.Question,
            "b/child" to RowStatus.Running,
            "ab/child" to RowStatus.Running,
        )
        val result = subagentStatusFor("a", all)
        assertEquals(listOf("child-1", "child-1/grandchild", "child-2"), result.keys.toList())
        assertEquals(RowStatus.Approval, result["child-1"])
        assertEquals(RowStatus.Question, result["child-1/grandchild"])
        assertEquals(RowStatus.Idle, result["child-2"])
    }

    @Test fun `an empty session id has no subagents and a session without children is empty`() {
        assertEquals(emptyMap<String, RowStatus>(), subagentStatusFor("", mapOf("a/child" to RowStatus.Running)))
        assertEquals(emptyMap<String, RowStatus>(), subagentStatusFor("missing", mapOf("a/child" to RowStatus.Running)))
    }
}
