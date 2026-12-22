package io.github.jackwener.dsh.core.capability.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM unit tests for the SAF whitelist root registry (pure logic, no Android API). */
class SafRootRegistryTest {
    private val root = "/storage/emulated/0"

    private fun registry() = SafRootRegistry(root)

    private fun SafRootRegistry.grantSd(sub: String, now: Long = 1000L, ttl: Long? = null) = grant(
        uri = "content://com.android.externalstorage.documents/tree/primary%3A$sub",
        path = "/sdcard/$sub",
        source = SafSource.User,
        reason = "test",
        grantedAt = now,
        expiresAt = ttl?.let { now + it },
    )

    @Test fun `nothing is reachable before any root is granted`() {
        val r = registry()
        val d = r.decide("/sdcard/Download/a.pdf", now = 2000L)
        assertTrue(d is SafDecision.Denied)
        assertEquals(SafDenial.NOT_GRANTED, (d as SafDecision.Denied).code)
    }

    @Test fun `a granted root covers itself and its children only`() {
        val r = registry()
        r.grantSd("Download")
        assertTrue(r.decide("/sdcard/Download/a.pdf", 2000L) is SafDecision.Allowed)
        assertTrue(r.decide("/sdcard/Download/sub/b.txt", 2000L) is SafDecision.Allowed)
        assertTrue(r.decide("/sdcard/Download", 2000L) is SafDecision.Allowed)
        // boundary: a sibling whose name merely starts with the root name is NOT covered
        assertTrue(r.decide("/sdcard/Downloads/a.pdf", 2000L) is SafDecision.Denied)
        assertTrue(r.decide("/sdcard/DCIM/a.jpg", 2000L) is SafDecision.Denied)
    }

    @Test fun `storage aliases resolve to the same root`() {
        val r = registry()
        r.grantSd("Download")
        assertTrue(r.decide("/storage/emulated/0/Download/a.pdf", 2000L) is SafDecision.Allowed)
        assertTrue(r.decide("/mnt/sdcard/Download/a.pdf", 2000L) is SafDecision.Allowed)
        assertTrue(r.decide("/storage/self/primary/Download/a.pdf", 2000L) is SafDecision.Allowed)
        // relative paths are joined to the external root before matching
        assertTrue(r.decide("Download/a.pdf", 2000L) is SafDecision.Allowed)
    }

    @Test fun `dotdot is collapsed before matching so a traversal cannot escape a root`() {
        val r = registry()
        r.grantSd("Download")
        assertTrue(r.decide("/sdcard/Download/../DCIM/a.jpg", 2000L) is SafDecision.Denied)
        assertTrue(r.decide("/sdcard/Download/sub/../a.pdf", 2000L) is SafDecision.Allowed)
    }

    @Test fun `matching is case insensitive like shared storage`() {
        val r = registry()
        r.grantSd("Download")
        assertTrue(r.decide("/sdcard/download/a.pdf", 2000L) is SafDecision.Allowed)
        assertTrue(r.decide("/sdcard/DOWNLOAD/A.PDF", 2000L) is SafDecision.Allowed)
    }

    @Test fun `a temporary root expires and reports saf_expired instead of saf_not_granted`() {
        val r = registry()
        r.grantSd("Download", now = 1000L, ttl = 500L)
        assertTrue(r.decide("/sdcard/Download/a.pdf", 1200L) is SafDecision.Allowed)
        val d = r.decide("/sdcard/Download/a.pdf", 1600L)
        assertTrue(d is SafDecision.Denied)
        assertEquals(SafDenial.EXPIRED, (d as SafDecision.Denied).code)
        // the expired entry is purged from the active list
        assertTrue(r.active(1600L).isEmpty())
    }

    @Test fun `grantableParent resolves the nearest existing grantable directory`() {
        val r = registry()
        val existing = setOf("/storage/emulated/0", "/storage/emulated/0/Documents", "/storage/emulated/0/Download/sub")
        val exists: (String) -> Boolean = { it in existing }
        assertEquals("/storage/emulated/0/Download/sub", r.grantableParent("Download/sub/new.txt", exists))
        assertEquals("/storage/emulated/0/Documents", r.grantableParent("Documents/a.txt", exists))
        // The public root and Download root are never returned as a requestable directory.
        assertNull(r.grantableParent("Download/a.txt", exists))
        assertNull(r.grantableParent("new.txt", exists))
    }

    @Test fun `public root and its ancestors are never valid covering selections`() {
        val r = registry()
        assertTrue(!r.selectionCovers("Download/new", "/"))
        assertTrue(!r.selectionCovers("Download/new", "/storage/emulated/0"))
        assertTrue(!r.selectionCovers("Download/new", "/storage/emulated"))
        assertTrue(!r.selectionCovers("Download/new", "/storage/emulated/0/Download"))
        assertTrue(r.selectionCovers("Download/sub/new", "/storage/emulated/0/Download/sub"))
        assertTrue(r.selectionCovers("Documents/a.txt", "/storage/emulated/0/Documents"))
        // Every user's own external root is used verbatim, with no hardcoded user id.
        for (user in listOf(0, 10, 11, 99)) {
            val multi = SafRootRegistry("/storage/emulated/$user")
            assertTrue(!multi.selectionCovers("Download/new", "/storage/emulated/$user"))
            assertTrue(!multi.selectionCovers("Download/new", "/storage/emulated/$user/Download"))
            assertTrue(multi.selectionCovers("Download/sub/new", "/storage/emulated/$user/Download/sub"))
        }
    }

    @Test fun `only the public root and Download root are platform-ungrantable`() {
        val r = registry()
        assertEquals(SafDenial.NOT_GRANTABLE, (r.decide("Download", 2000L) as SafDecision.Denied).code)
        assertEquals(SafDenial.NOT_GRANTABLE, (r.decide("/", 2000L) as SafDecision.Denied).code)
        for (user in listOf(10, 11, 99)) {
            val multi = SafRootRegistry("/storage/emulated/$user")
            assertEquals(SafDenial.NOT_GRANTABLE, (multi.decide("Download", 2000L) as SafDecision.Denied).code)
            assertEquals(SafDenial.NOT_GRANTED, (multi.decide("Documents/a.txt", 2000L) as SafDecision.Denied).code)
        }
        // Ordinary directories and Download children ask for a grant, not a platform error.
        assertEquals(SafDenial.NOT_GRANTED, (r.decide("Documents/a.txt", 2000L) as SafDecision.Denied).code)
        assertEquals(SafDenial.NOT_GRANTED, (r.decide("/sdcard/Download/a.txt", 2000L) as SafDecision.Denied).code)
        r.grant("content://x/sub", "/sdcard/Download/sub", SafSource.Request, "jit", 1000L)
        assertTrue(r.decide("/sdcard/Download/sub/a.txt", 2000L) is SafDecision.Allowed)
    }

    @Test fun `a Download subfolder remains usable and creating inside it does not ask for the forbidden root`() {
        val r = registry()
        val sub = r.grant("content://x/download-sub", "/sdcard/Download/project", SafSource.Request, "jit", 1000L)
        assertEquals("content://x/download-sub", sub.uri)
        // A path under an explicitly granted Download subfolder is allowed, including a new child.
        assertTrue(r.decide("/sdcard/Download/project/new/note.txt", 2000L) is SafDecision.Allowed)
        // A raw Download root is never accepted as a covering selection.
        assertTrue(!r.selectionCovers("/sdcard/Download/project/new", "/sdcard/Download"))
        // But selecting the real subfolder covers the same target.
        assertTrue(r.selectionCovers("/sdcard/Download/project/new", "/sdcard/Download/project"))
    }

    @Test fun `a permanent root has no expiry`() {
        val r = registry()
        val granted = r.grantSd("Work")
        assertNull(granted.expiresAt)
        assertTrue(r.decide("/sdcard/Work/x.txt", Long.MAX_VALUE) is SafDecision.Allowed)
    }

    @Test fun `an expired temporary root is not resurrected by a second grant`() {
        val r = registry()
        r.grantSd("Download", now = 1000L, ttl = 500L)
        // re-granting the same uri replaces the entry (permanent now)
        r.grant(
            uri = "content://com.android.externalstorage.documents/tree/primary%3ADownload",
            path = "/sdcard/Download", source = SafSource.User, reason = "again",
            grantedAt = 2000L, expiresAt = null,
        )
        assertTrue(r.decide("/sdcard/Download/a.pdf", 9999L) is SafDecision.Allowed)
        assertEquals(1, r.active(9999L).size)
    }

    @Test fun `revoke removes the root and bumps the epoch`() {
        val r = registry()
        val g = r.grantSd("Download")
        val before = r.epoch
        assertNotNull(r.revoke(g.uri))
        assertTrue(r.epoch > before)
        assertTrue(r.decide("/sdcard/Download/a.pdf", 2000L) is SafDecision.Denied)
        assertNull(r.revoke(g.uri)) // idempotent
    }

    @Test fun `revoke notifies listeners and a throwing listener does not break it`() {
        val r = registry()
        val g = r.grantSd("Download")
        val seen = mutableListOf<String>()
        r.onRevoke { error("boom") }
        r.onRevoke { seen += it.uri }
        r.revoke(g.uri)
        assertEquals(listOf(g.uri), seen)
        assertTrue(r.active(2000L).isEmpty())
    }

    @Test fun `unsubscribe stops further revoke notifications`() {
        val r = registry()
        val seen = mutableListOf<String>()
        val off = r.onRevoke { seen += it.uri }
        val a = r.grantSd("A")
        r.revoke(a.uri)
        off()
        val b = r.grantSd("B")
        r.revoke(b.uri)
        assertEquals(listOf(a.uri), seen)
    }

    @Test fun `active lists roots in grant order`() {
        val r = registry()
        val first = r.grant("content://x/1", "/sdcard/B", SafSource.User, "b", grantedAt = 2000L)
        val second = r.grant("content://x/2", "/sdcard/A", SafSource.Request, "a", grantedAt = 1000L)
        assertEquals(listOf(second.uri, first.uri), r.active(3000L).map { it.uri })
    }

    @Test fun `snapshot keeps expired roots so reconcile can tell them from unknown grants`() {
        val r = registry()
        r.grantSd("Download", now = 1000L, ttl = 500L)
        assertTrue(r.active(1600L).isEmpty())
        // snapshot still has the expired entry (active() purged its own view but roots map is intact)
        assertEquals(1, r.snapshot().size)
    }

    @Test fun `reconcile releases an expired temporary root instead of restoring it as permanent`() {
        val r = registry()
        val g = r.grantSd("Download", now = 1000L, ttl = 500L)
        // system still holds the persisted grant; the TTL has elapsed.
        val plan = r.reconcilePlan(r.snapshot(), setOf(g.uri), now = 1600L)
        assertTrue(plan.toRevoke.isEmpty())
        assertEquals(setOf(g.uri), plan.toRelease)
        assertTrue(plan.toRestore.isEmpty())
    }

    @Test fun `reconcile restores a genuinely unknown persisted grant`() {
        val r = registry()
        val plan = r.reconcilePlan(emptyList(), setOf("content://x/unknown"), now = 1600L)
        assertTrue(plan.toRevoke.isEmpty())
        assertTrue(plan.toRelease.isEmpty())
        assertEquals(setOf("content://x/unknown"), plan.toRestore)
    }

    @Test fun `reconcile revokes a registry root whose system grant was cleared`() {
        val r = registry()
        val g = r.grantSd("Download")
        val plan = r.reconcilePlan(r.snapshot(), emptySet(), now = 1600L)
        assertEquals(setOf(g.uri), plan.toRevoke)
        assertTrue(plan.toRelease.isEmpty())
        assertTrue(plan.toRestore.isEmpty())
    }

    // ---- 作用域隔离（m00893：会话间不共享私有授权）----

    @Test fun `session root is invisible to another session`() {
        val r = registry()
        r.grant("content://x/s1", "/sdcard/Private", SafSource.Request, "jit", grantedAt = 1000L,
            scope = SafScope.Session, sessionId = "s1")
        assertTrue(r.decide("/sdcard/Private/a.txt", 2000L, "s1") is SafDecision.Allowed)
        assertTrue(r.decide("/sdcard/Private/a.txt", 2000L, "s2") is SafDecision.Denied)
        assertTrue(r.decide("/sdcard/Private/a.txt", 2000L, null) is SafDecision.Denied)
    }

    @Test fun `global root is visible to every session`() {
        val r = registry()
        r.grant("content://x/g", "/sdcard/Shared", SafSource.User, "settings", grantedAt = 1000L)
        assertTrue(r.decide("/sdcard/Shared/a.txt", 2000L, "s1") is SafDecision.Allowed)
        assertTrue(r.decide("/sdcard/Shared/a.txt", 2000L, "s2") is SafDecision.Allowed)
        assertTrue(r.decide("/sdcard/Shared/a.txt", 2000L, null) is SafDecision.Allowed)
    }

    @Test fun `reconcile ignores session roots`() {
        val r = registry()
        val session = r.grant("content://x/s1", "/sdcard/Private", SafSource.Request, "jit", grantedAt = 1000L,
            scope = SafScope.Session, sessionId = "s1")
        // 会话根不请求系统持久授权，persisted 为空；reconcile 不得撤销它（由会话生命周期清理）。
        val plan = r.reconcilePlan(r.snapshot(), emptySet(), now = 1600L)
        assertTrue(plan.toRevoke.isEmpty())
        assertTrue(plan.toRelease.isEmpty())
        assertTrue(plan.toRestore.isEmpty())
    }

    @Test fun `revokeSession only clears that session's private roots`() {
        val r = registry()
        r.grant("content://x/s1", "/sdcard/A", SafSource.Request, "jit", grantedAt = 1000L, scope = SafScope.Session, sessionId = "s1")
        r.grant("content://x/s2", "/sdcard/B", SafSource.Request, "jit", grantedAt = 1000L, scope = SafScope.Session, sessionId = "s2")
        r.grant("content://x/g", "/sdcard/C", SafSource.User, "settings", grantedAt = 1000L)
        val cleared = r.revokeSession("s1")
        assertEquals(1, cleared.size)
        assertTrue(r.decide("/sdcard/A/a.txt", 2000L, "s1") is SafDecision.Denied)
        assertTrue(r.decide("/sdcard/B/b.txt", 2000L, "s2") is SafDecision.Allowed)
        assertTrue(r.decide("/sdcard/C/c.txt", 2000L, "s1") is SafDecision.Allowed)
    }

    @Test fun `isAllowed matches decide on scope and expiry`() {
        val r = registry()
        r.grant("content://x/g", "/sdcard/Shared", SafSource.User, "settings", grantedAt = 1000L)
        r.grant("content://x/s1", "/sdcard/Private", SafSource.Request, "jit", grantedAt = 1000L,
            scope = SafScope.Session, sessionId = "s1")
        r.grant("content://x/expired", "/sdcard/Temp", SafSource.Request, "jit", grantedAt = 1000L,
            scope = SafScope.Session, sessionId = "s1", expiresAt = 1500L)
        // 快路径与 decide 在允许/拒绝/过期/作用域上必须一致，否则 file_search 会漏或泄露。
        assertEquals(
            r.decide("/sdcard/Shared/a.txt", 1200L, "s2") is SafDecision.Allowed,
            r.isAllowed("/sdcard/Shared/a.txt", 1200L, "s2"),
        )
        assertEquals(
            r.decide("/sdcard/Private/a.txt", 1200L, "s1") is SafDecision.Allowed,
            r.isAllowed("/sdcard/Private/a.txt", 1200L, "s1"),
        )
        assertEquals(
            r.decide("/sdcard/Private/a.txt", 1200L, "s2") is SafDecision.Allowed,
            r.isAllowed("/sdcard/Private/a.txt", 1200L, "s2"),
        )
        assertEquals(
            r.decide("/sdcard/Temp/a.txt", 1600L, "s1") is SafDecision.Allowed,
            r.isAllowed("/sdcard/Temp/a.txt", 1600L, "s1"),
        )
    }

    @Test fun `replaceGlobal preserves session roots`() {
        val r = registry()
        val session = r.grant("content://x/s1", "/sdcard/Private", SafSource.Request, "jit", grantedAt = 1000L,
            scope = SafScope.Session, sessionId = "s1")
        val global = r.grant("content://x/g", "/sdcard/Shared", SafSource.User, "settings", grantedAt = 1000L)
        r.replaceGlobal(listOf(global.copy(reason = "reloaded")), 2000L)
        assertTrue(r.decide("/sdcard/Private/a.txt", 2000L, "s1") is SafDecision.Allowed)
        assertTrue(r.decide("/sdcard/Shared/a.txt", 2000L, "s1") is SafDecision.Allowed)
    }

    @Test fun `visible lists global and current-session active roots only`() {
        val r = registry()
        r.grant("content://x/g", "/sdcard/Shared", SafSource.User, "settings", grantedAt = 1000L)
        r.grant("content://x/s1", "/sdcard/Private", SafSource.Request, "jit", grantedAt = 1000L,
            scope = SafScope.Session, sessionId = "s1")
        r.grant("content://x/s2", "/sdcard/Other", SafSource.Request, "jit", grantedAt = 1000L,
            scope = SafScope.Session, sessionId = "s2")
        r.grant("content://x/old", "/sdcard/Old", SafSource.Request, "jit", grantedAt = 1000L, expiresAt = 1500L,
            scope = SafScope.Session, sessionId = "s1")
        assertEquals(
            listOf("/storage/emulated/0/Private", "/storage/emulated/0/Shared"),
            r.visible(now = 2000L, sessionId = "s1").map { it.path },
        )
        assertEquals(listOf("/storage/emulated/0/Other", "/storage/emulated/0/Shared"), r.visible(now = 2000L, sessionId = "s2").map { it.path })
        assertEquals(listOf("/storage/emulated/0/Shared"), r.visible(now = 2000L, sessionId = null).map { it.path })
    }
}
