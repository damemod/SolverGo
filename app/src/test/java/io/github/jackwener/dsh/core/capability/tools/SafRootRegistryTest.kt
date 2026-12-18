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
}
