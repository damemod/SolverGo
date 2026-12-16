package io.github.jackwener.dsh.core.capability.tools

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM unit tests for the protected-path gate (pure logic, no Android API). */
class ProtectedPathsTest {
    private val root = "/storage/emulated/0"
    private val roots = ProtectedPaths.normalizeRoots(ProtectedPaths.DEFAULT, root)

    private fun blocked(p: String) = ProtectedPaths.isProtected(p, roots, root)

    @Test fun `default list does not protect Download`() {
        assertFalse(blocked("/sdcard/Download/a.pdf"))
        assertFalse(blocked("Download/a.pdf"))
    }

    @Test fun `default list protects private media folders`() {
        assertTrue(blocked("/sdcard/DCIM/a.jpg"))
        assertTrue(blocked("/sdcard/Pictures/x.png"))
        assertTrue(blocked("/sdcard/Movies/v.mp4"))
        assertTrue(blocked("/sdcard/.thumbnails/1.png"))
        assertTrue(blocked("/sdcard/.trash/old.txt"))
        assertTrue(blocked("/sdcard/Android/media/com.x/f.mp3"))
    }

    @Test fun `storage aliases are equivalent`() {
        // /sdcard, /storage/self/primary and /mnt/sdcard must all hit the same root.
        assertTrue(blocked("/storage/emulated/0/DCIM/a.jpg"))
        assertTrue(blocked("/storage/self/primary/DCIM/a.jpg"))
        assertTrue(blocked("/mnt/sdcard/DCIM/a.jpg"))
        assertTrue(blocked("DCIM/a.jpg")) // relative to external root
    }

    @Test fun `dotdot and dot segments are collapsed before matching`() {
        assertTrue(blocked("/sdcard/DCIM/../DCIM/secret.jpg"))
        assertTrue(blocked("/sdcard/./Pictures/./x.png"))
        // Escapes out of a protected folder into an unprotected one are NOT blocked.
        assertFalse(blocked("/sdcard/DCIM/../Download/a.pdf"))
    }

    @Test fun `matching is case insensitive on case-insensitive storage`() {
        assertTrue(blocked("/sdcard/dcim/a.jpg"))
        assertTrue(blocked("/sdcard/PICTURES/x.png"))
    }

    @Test fun `prefix needs a boundary - DCIMX is not DCIM`() {
        assertTrue(blocked("/sdcard/DCIM/a.jpg"))
        assertFalse(blocked("/sdcard/DCIMX/a.jpg"))
        assertFalse(blocked("/sdcard/DCIM-backup/a.jpg"))
    }

    @Test fun `the protected folder itself is blocked too`() {
        assertTrue(blocked("/sdcard/DCIM"))
        assertTrue(blocked("/sdcard/Android/media"))
    }

    @Test fun `empty list means nothing is protected`() {
        assertFalse(ProtectedPaths.isProtected("/sdcard/DCIM/a.jpg", emptyList(), root))
    }

    @Test fun `a user-extended list protects folders the default does not`() {
        // FileTools only applies the saved list once the settings flow has emitted; until then it
        // treats every path as protected (fail-closed). This test pins the other half of that
        // contract: with the extended list applied, Download really is refused, which is exactly
        // what a default-list check would have let through.
        val extended = ProtectedPaths.normalizeRoots(ProtectedPaths.DEFAULT + "Download", root)
        assertTrue(ProtectedPaths.isProtected("/sdcard/Download/receipt.pdf", extended, root))
        // And a folder outside both lists stays allowed.
        assertFalse(ProtectedPaths.isProtected("/sdcard/Music/a.mp3", extended, root))
    }

    @Test fun `targetsOf extracts real file tool arguments`() {
        fun obj(vararg pairs: Pair<String, kotlinx.serialization.json.JsonElement>) =
            buildJsonObject { pairs.forEach { (k, v) -> put(k, v) } }
        fun arr(vararg values: String) = buildJsonArray { values.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }

        assertTrue(ProtectedPaths.targetsOf("file_read", obj("path" to kotlinx.serialization.json.JsonPrimitive("/sdcard/DCIM/a.jpg"))).contains("/sdcard/DCIM/a.jpg"))
        assertTrue(ProtectedPaths.targetsOf("file_stat", obj("paths" to arr("/sdcard/DCIM"))).contains("/sdcard/DCIM"))
        assertTrue(ProtectedPaths.targetsOf("file_move", obj("items" to buildJsonArray {
            add(buildJsonObject { put("from", "/sdcard/DCIM/a"); put("to", "/sdcard/Download/a") })
        })) == listOf("/sdcard/DCIM/a", "/sdcard/Download/a"))
        assertTrue(ProtectedPaths.targetsOf("archive_create", obj(
            "paths" to arr("/sdcard/DCIM"), "output" to kotlinx.serialization.json.JsonPrimitive("/sdcard/out.zip"))).contains("/sdcard/out.zip"))
        assertTrue(ProtectedPaths.targetsOf("some_unknown_tool", obj("path" to kotlinx.serialization.json.JsonPrimitive("/sdcard/DCIM"))).isEmpty())
    }

    @Test fun `normalize collapses a leading alias`() {
        assertTrue(ProtectedPaths.normalize("/sdcard/DCIM", root) == "/storage/emulated/0/DCIM")
        // `..` is folded BEFORE the alias table runs, so /mnt/sdcard/../Pictures becomes
        // /mnt/Pictures (the alias prefix is gone by then). A path that still carries the
        // alias after folding is the case that actually exercises alias collapsing.
        assertTrue(ProtectedPaths.normalize("/mnt/sdcard/Download/../Pictures", root) == "/storage/emulated/0/Pictures")
        // The behaviour this test pins down for the alias-then-dotdot order:
        assertTrue(ProtectedPaths.normalize("/mnt/sdcard/../Pictures", root) == "/mnt/Pictures")
    }
}
