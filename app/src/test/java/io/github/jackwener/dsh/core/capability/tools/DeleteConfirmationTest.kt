package io.github.jackwener.dsh.core.capability.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM unit tests for the SAF two-stage deletion token table (no Android API). */
class DeleteConfirmationTest {

    private fun table(ttl: Long = DeleteConfirmation.DEFAULT_TTL_MS) = DeleteConfirmation(ttl)

    @Test fun issueConsumeRoundTripBindsSessionAndPaths() {
        val t = table()
        val id = mapOf("/sdcard/a.txt" to DeleteConfirmation.Identity(10L, 100L))
        val token = t.issue("session-1", listOf("/sdcard/a.txt"), id, now = 1_000L)
        val entry = t.consume(token, "session-1", now = 2_000L)
        assertNotNull(entry)
        assertEquals(listOf("/sdcard/a.txt"), entry!!.paths)
        assertEquals(10L, entry.identity["/sdcard/a.txt"]!!.size)
    }

    @Test fun consumeIsOnceAndBurnsTokenOnReplay() {
        val t = table()
        val token = t.issue("s", listOf("/sdcard/a"), emptyMap(), now = 0L)
        assertNotNull(t.consume(token, "s", now = 1L))
        assertNull("one-shot: second consume must fail", t.consume(token, "s", now = 2L))
    }

    @Test fun wrongSessionBurnsTokenToo() {
        val t = table()
        val token = t.issue("owner", listOf("/sdcard/a"), emptyMap(), now = 0L)
        assertNull(t.consume(token, "attacker", now = 1L))
        assertNull("wrong-session consume still burns (fail-closed)", t.consume(token, "owner", now = 2L))
    }

    @Test fun expiredTokenIsRejected() {
        val t = table(ttl = 60_000L)
        val token = t.issue("s", listOf("/sdcard/a"), emptyMap(), now = 0L)
        assertNull(t.consume(token, "s", now = 60_001L))
    }

    @Test fun clockRollbackIsRejected() {
        val t = table()
        val token = t.issue("s", listOf("/sdcard/a"), emptyMap(), now = 10_000L)
        assertNull(t.consume(token, "s", now = 9_999L))
    }

    @Test fun purgeDropsExpiredAndKeepsLive() {
        val t = table(ttl = 60_000L)
        t.issue("s", listOf("/old"), emptyMap(), now = 0L)
        t.issue("s", listOf("/new"), emptyMap(), now = 50_000L)
        t.purge(now = 61_000L)
        assertEquals("only the live token remains", 1, t.pendingCount())
    }

    @Test fun multipleTokensAreIndependent() {
        val t = table()
        val a = t.issue("s", listOf("/a"), emptyMap(), now = 0L)
        val b = t.issue("s", listOf("/b"), emptyMap(), now = 0L)
        assertTrue(a != b)
        assertNotNull(t.consume(a, "s", now = 1L))
        assertNotNull(t.consume(b, "s", now = 1L))
        assertEquals(0, t.pendingCount())
    }

    @Test fun collapseOverlapsKeepsOnlyOutermostPathsInInputOrder() {
        // Parent+child in the same batch reduce to the parent (the only path actually deleted).
        // Applied identically in probe and confirm so a child-first delete cannot invalidate the
        // parent's identity snapshot. Path-boundary aware: /a does not cover /ab.
        assertEquals(listOf("/sdcard/dir"),
            DeleteConfirmation.collapseOverlaps(listOf("/sdcard/dir", "/sdcard/dir/a.txt", "/sdcard/dir/sub/b.txt")))
        assertEquals(listOf("/sdcard/dir", "/sdcard/other"),
            DeleteConfirmation.collapseOverlaps(listOf("/sdcard/dir/a", "/sdcard/dir", "/sdcard/other")))
        // /a covers /a/b but NOT /ab (no trailing slash at the boundary).
        assertEquals(listOf("/a", "/ab"), DeleteConfirmation.collapseOverlaps(listOf("/a", "/ab", "/a/b")))
        assertEquals(emptyList<String>(), DeleteConfirmation.collapseOverlaps(emptyList()))
    }
}
