package io.github.jackwener.dsh.core.capability.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM tests for SafCatalog snapshot lifecycle, weighting and traversal parity. */
class SafCatalogTest {
    private val root = SafRoot(
        uri = "content://com.android.externalstorage.documents/tree/primary%3ADownload",
        path = "/storage/emulated/0/Download",
        source = SafSource.User,
        reason = "test",
        grantedAt = 1L,
        scope = SafScope.Global,
    )

    private fun e(name: String, dir: Boolean = false, size: Long = 0, mtime: Long = 0) =
        SafEntry("primary:Download/$name", name, dir, size, mtime)

    private fun sampleChildren(): Map<String, List<SafEntry>> = mapOf(
        root.path to listOf(e("z.txt", size = 1), e("a", dir = true), e("B.txt", size = 2)),
        "${root.path}/a" to listOf(e("inner.txt", size = 3), e("sub", dir = true)),
        "${root.path}/a/sub" to listOf(e("deep.txt", size = 4)),
    )

    @Test fun `ttl tiers by scope and grant count weighting`() {
        assertEquals(60_000L, SafCatalogPolicy.ttlMs(SafScope.Turn, 1))
        assertEquals(5 * 60_000L, SafCatalogPolicy.ttlMs(SafScope.Session, 1))
        assertEquals(10 * 60_000L, SafCatalogPolicy.ttlMs(SafScope.Global, 1))
        assertEquals(30 * 60_000L, SafCatalogPolicy.ttlMs(SafScope.Global, 3))
        // grant count is clamped to 1..9
        assertEquals(60_000L, SafCatalogPolicy.ttlMs(SafScope.Turn, 0))
        assertEquals(90 * 60_000L, SafCatalogPolicy.ttlMs(SafScope.Global, 99))
    }

    @Test fun `fresh follows ttl and grant count`() {
        var now = 1_000L
        val catalog = SafCatalog(now = { now })
        catalog.put(root, sampleChildren(), grantCount = 1, scannedAt = now)
        val snap = catalog.snapshot(root.uri)!!
        assertTrue(catalog.fresh(snap))
        now += 10 * 60_000L // exactly at TTL -> stale
        assertFalse(catalog.fresh(snap))

        // A root granted repeatedly lives longer.
        val hot = SafCatalog(now = { now })
        hot.put(root, sampleChildren(), grantCount = 3, scannedAt = now)
        val hotSnap = hot.snapshot(root.uri)!!
        assertTrue(hot.fresh(hotSnap))
        now += 29 * 60_000L
        assertTrue(hot.fresh(hotSnap))
        now += 60_000L
        assertFalse(hot.fresh(hotSnap))
    }

    @Test fun `dropPath clears the root and nested roots`() {
        val catalog = SafCatalog()
        val nested = root.copy(uri = "content://nested", path = "${root.path}/a")
        val other = root.copy(uri = "content://other", path = "/storage/emulated/0/DCIM")
        catalog.put(root, sampleChildren())
        catalog.put(nested, emptyMap())
        catalog.put(other, emptyMap())
        catalog.dropPath(root.path)
        assertNull(catalog.snapshot(root.uri))
        assertNull(catalog.snapshot(nested.uri))
        assertNotNull(catalog.snapshot(other.uri))
    }

    @Test fun `invalidate drops covering snapshots only`() {
        val catalog = SafCatalog()
        val other = root.copy(uri = "content://other", path = "/storage/emulated/0/DCIM")
        catalog.put(root, sampleChildren())
        catalog.put(other, emptyMap())
        catalog.invalidate("${root.path}/a/inner.txt")
        assertNull(catalog.snapshot(root.uri))
        assertNotNull(catalog.snapshot(other.uri))
    }

    @Test fun `retain keeps only active global root paths`() {
        val catalog = SafCatalog()
        catalog.put(root, sampleChildren())
        catalog.put(root.copy(uri = "content://gone", path = "/storage/emulated/0/DCIM"), emptyMap())
        catalog.retain(setOf(root.path))
        assertNotNull(catalog.snapshot(root.uri))
        assertNull(catalog.snapshot("content://gone"))
    }

    @Test fun `trim evicts lower grant count then older scan`() {
        val a = root.copy(uri = "a", path = "/storage/emulated/0/A")
        val b = root.copy(uri = "b", path = "/storage/emulated/0/B")
        val c = root.copy(uri = "c", path = "/storage/emulated/0/C")
        fun kids(n: Int) = mapOf(a.path to List(n) { e("f$it.txt") })
        val catalog = SafCatalog(maxTotalEntries = 10)
        catalog.put(a, kids(4), grantCount = 5, scannedAt = 1)
        catalog.put(b, kids(4), grantCount = 1, scannedAt = 2)
        catalog.put(c, kids(4), grantCount = 3, scannedAt = 3)
        // 12 > 10 -> evict lowest grantCount (b)
        assertNull(catalog.snapshot("b"))
        assertNotNull(catalog.snapshot("a"))
        assertNotNull(catalog.snapshot("c"))
        assertTrue(catalog.totalEntries() <= 10)
    }

    @Test fun `snapshot traversal matches real DFS ordering and depth rule`() {
        val catalog = SafCatalog()
        catalog.put(root, sampleChildren())
        val snap = catalog.snapshot(root.uri)!!
        val visited = ArrayList<String>()
        SafCatalogQuery.forEachEntry(snap, root.path, recursive = true, sorted = true, allowed = { true }) { p, _ ->
            visited += p; true
        }
        assertEquals(
            listOf(
                "${root.path}/a",
                "${root.path}/a/sub",
                "${root.path}/a/sub/deep.txt",
                "${root.path}/a/inner.txt",
                "${root.path}/B.txt",
                "${root.path}/z.txt",
            ),
            visited,
        )
        // non-recursive only lists direct children, sorted dir-first then name
        val direct = ArrayList<String>()
        SafCatalogQuery.forEachEntry(snap, root.path, recursive = false, sorted = true, allowed = { true }) { p, _ ->
            direct += p; true
        }
        assertEquals(listOf("${root.path}/a", "${root.path}/B.txt", "${root.path}/z.txt"), direct)
    }

    @Test fun `snapshot traversal honours allowed filter and unsorted provider order`() {
        val catalog = SafCatalog()
        catalog.put(root, sampleChildren())
        val snap = catalog.snapshot(root.uri)!!
        val visited = ArrayList<String>()
        SafCatalogQuery.forEachEntry(snap, root.path, recursive = false, sorted = false,
            allowed = { it != "${root.path}/a" }) { p, _ -> visited += p; true }
        assertEquals(listOf("${root.path}/z.txt", "${root.path}/B.txt"), visited)
    }

    @Test fun `early stop terminates traversal`() {
        val catalog = SafCatalog()
        catalog.put(root, sampleChildren())
        val snap = catalog.snapshot(root.uri)!!
        var count = 0
        SafCatalogQuery.forEachEntry(snap, root.path, recursive = true, sorted = true, allowed = { true }) { _, _ ->
            count++; count < 2
        }
        assertEquals(2, count)
    }
}
