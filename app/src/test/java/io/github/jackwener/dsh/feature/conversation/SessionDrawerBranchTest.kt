package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.data.SessionEntity
import org.junit.Assert.assertEquals
import org.junit.Test

/** Branch tree must place forks under their source without new fields or Room migration. */
class SessionDrawerBranchTest {
    private fun session(id: String, forkOf: String? = null) = SessionEntity(id, id, 0L, 0L, forkOf = forkOf)

    @Test fun `forks nest under their source and stay visible`() {
        val root = session("a")
        val child = session("b", "a")
        val grand = session("c", "b")
        val other = session("d")
        val ordered = branchOrder(listOf(grand, other, root, child))
        assertEquals(listOf("d", "a", "b", "c"), ordered.map { it.first.id })
        assertEquals(listOf(0, 0, 1, 2), ordered.map { it.second })
    }

    @Test fun `orphan forks remain top-level roots`() {
        val orphan = session("x", "missing")
        assertEquals(listOf("x"), branchOrder(listOf(orphan)).map { it.first.id })
        assertEquals(listOf(0), branchOrder(listOf(orphan)).map { it.second })
    }
}
