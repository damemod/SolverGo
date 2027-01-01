package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Task-scoped grants: one card answer covers the anchor plus same-folder sibling writers,
 * nothing else; the grant dies with the turn or its TTL, and revoking a SAF root drops it.
 */
class IntentGrantsTest {
    private var now = 1_000_000L
    private val grants = IntentGrants(ttlMs = 60_000L, now = { now })

    private val folder = "file_write" to "/storage/emulated/0/Project/**"

    @Test fun `a folder anchor expands to the write family with the same resource only`() {
        val anchor = ScopeKey(folder.first, folder.second)
        val bundle = IntentScopes.bundle(anchor) { true }
        assertEquals(
            setOf("file_write", "file_mkdir", "archive_create", "archive_extract"),
            bundle.map { it.tool }.toSet(),
        )
        assertTrue(bundle.all { it.resource == anchor.resource })
        assertTrue("file_move must never be a sibling of a write anchor", bundle.none { it.tool == "file_move" })
    }

    @Test fun `a move anchor is not widened and an eligible filter can only shrink a bundle`() {
        val move = ScopeKey("file_move", "/storage/emulated/0/Project/**")
        assertEquals(listOf(move), IntentScopes.bundle(move) { true })

        val anchor = ScopeKey(folder.first, folder.second)
        val shrunk = IntentScopes.bundle(anchor) { it != "archive_extract" }
        assertEquals(setOf("file_write", "file_mkdir", "archive_create"), shrunk.map { it.tool }.toSet())

        val host = ScopeKey("browser_open", "host:example.com")
        assertEquals(listOf(host), IntentScopes.bundle(host) { true })
    }

    @Test fun `the bundle digest is stable, differs per bundle and carries no path`() {
        val bundle = IntentScopes.bundle(ScopeKey(folder.first, folder.second)) { true }
        val d1 = IntentScopes.digestOf(bundle)
        assertEquals(d1, IntentScopes.digestOf(bundle.reversed()))
        assertFalse(d1.contains("/storage"))
        assertFalse(d1.contains("Project"))
        val other = IntentScopes.digestOf(listOf(ScopeKey(folder.first, "/storage/emulated/0/Other/**")))
        assertFalse(d1 == other)
    }

    @Test fun `a task grant covers its folder and deeper folders but not siblings or other tools`() {
        val bundle = IntentScopes.bundle(ScopeKey(folder.first, folder.second)) { true }
        grants.grant("s", bundle)

        assertNotNull(grants.allows("s", ScopeKey("file_write", "/storage/emulated/0/Project/**")))
        assertNotNull(grants.allows("s", ScopeKey("file_write", "/storage/emulated/0/Project/sub/**")))
        assertNotNull(grants.allows("s", ScopeKey("file_mkdir", "/storage/emulated/0/Project/**")))
        assertNull(grants.allows("s", ScopeKey("file_write", "/storage/emulated/0/Other/**")))
        assertNull(grants.allows("s", ScopeKey("file_delete", "/storage/emulated/0/Project/**")))
    }

    @Test fun `a task grant expires, revokes per grant and dies with the session`() {
        val g = grants.grant("s", listOf(ScopeKey("file_write", "/storage/emulated/0/Project/**")))
        assertTrue(grants.revoke("s", g.id))
        assertNull(grants.allows("s", ScopeKey("file_write", "/storage/emulated/0/Project/**")))

        grants.grant("s", listOf(ScopeKey("file_write", "/storage/emulated/0/Project/**")))
        now += 60_000L
        assertNull(grants.allows("s", ScopeKey("file_write", "/storage/emulated/0/Project/**")))
        assertEquals(0, grants.size())

        grants.grant("s", listOf(ScopeKey("file_write", "/storage/emulated/0/Project/**")))
        grants.grant("other", listOf(ScopeKey("file_write", "/storage/emulated/0/Project/**")))
        assertEquals(1, grants.revokeSession("s"))
        assertNull(grants.allows("s", ScopeKey("file_write", "/storage/emulated/0/Project/**")))
        assertNotNull(grants.allows("other", ScopeKey("file_write", "/storage/emulated/0/Project/**")))
    }

    @Test fun `revoking a SAF root drops every task grant holding a scope under it`() {
        grants.grant("a", listOf(ScopeKey("file_write", "/storage/emulated/0/Project/**")))
        grants.grant("b", listOf(ScopeKey("file_write", "/storage/emulated/0/Other/**")))
        assertEquals(1, grants.revokeUnder("/storage/emulated/0/Project"))
        assertNull(grants.allows("a", ScopeKey("file_write", "/storage/emulated/0/Project/**")))
        assertNotNull(grants.allows("b", ScopeKey("file_write", "/storage/emulated/0/Other/**")))
    }

    /** B02 P-A1-05: the card's task-grant TTL is displayed from the real constant, never hardcoded. */
    @Test fun `pending approval shows the real task-grant TTL in minutes`() {
        val minutes = (IntentGrants.TTL_MS / 60_000L).toInt()
        assertEquals(minutes, PendingApproval(
            requestKey = "k", sessionId = "s", toolName = "file_read", callId = null,
            reason = null, arguments = null, risk = io.github.jackwener.dsh.core.model.Risk.read,
            canAlwaysAllow = false,
        ).intentTtlMinutes)
        assertEquals(30, minutes)
    }
}
