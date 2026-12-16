package io.github.jackwener.dsh.core.capability.tools

import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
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

    // --- CodeRabbit PR#8 regressions: ancestor recursion + share_to_app ---
    private fun ancestorHit(p: String) = ProtectedPaths.containsProtected(p, roots, root)

    @Test fun `containsProtected detects an ancestor of a protected root`() {
        // /sdcard is an ancestor of DCIM/Pictures/Android/media; isProtected("/sdcard") is false,
        // but archiving/deleting that subtree would touch the protected children.
        assertTrue(ancestorHit("/sdcard") != null)
        assertTrue(ancestorHit("/storage/emulated/0") != null)
        assertTrue(ancestorHit("/sdcard/Android") != null) // ancestor of Android/media
        // A sibling/inside path is NOT an "ancestor" (inside is handled by isProtected).
        assertTrue(ancestorHit("/sdcard/Download") == null)
        assertTrue(ancestorHit("/sdcard/DCIM") == null) // equal to a root, not its ancestor
        assertTrue(ancestorHit("/sdcard/DCIMX") == null) // boundary
        assertTrue(ancestorHit("/") == null) // root is not a meaningful ancestor
    }

    @Test fun `ancestorTargetsOf picks whole-subtree inputs but not file_move destination`() {
        fun obj(vararg pairs: Pair<String, kotlinx.serialization.json.JsonElement>) =
            buildJsonObject { pairs.forEach { (k, v) -> put(k, v) } }
        fun arr(vararg values: String) = buildJsonArray { values.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }

        assertTrue(ProtectedPaths.ancestorTargetsOf("archive_create", obj("paths" to arr("/sdcard/Work"))) == listOf("/sdcard/Work"))
        assertTrue(ProtectedPaths.ancestorTargetsOf("file_delete_probe", obj("paths" to arr("/sdcard/Work"))) == listOf("/sdcard/Work"))
        // file_move: only `from` is an ancestor candidate. `to=/sdcard/` must NOT be judged here
        // (it is an ancestor of every root and would reject a legitimate move to storage root);
        // the effective destination is re-checked in FileTools after the folder rewrite.
        val move = obj("items" to buildJsonArray {
            add(buildJsonObject { put("from", "/sdcard/Work"); put("to", "/sdcard/") })
        })
        assertTrue(ProtectedPaths.ancestorTargetsOf("file_move", move) == listOf("/sdcard/Work"))
        // archive_extract relies on per-entry isProtected; listing tools filter per item.
        assertTrue(ProtectedPaths.ancestorTargetsOf("archive_extract", obj("dest" to kotlinx.serialization.json.JsonPrimitive("/sdcard"))).isEmpty())
        assertTrue(ProtectedPaths.ancestorTargetsOf("file_list", obj("path" to kotlinx.serialization.json.JsonPrimitive("/sdcard"))).isEmpty())
    }

    @Test fun `targetsOf covers share_to_app paths`() {
        fun obj(vararg pairs: Pair<String, kotlinx.serialization.json.JsonElement>) =
            buildJsonObject { pairs.forEach { (k, v) -> put(k, v) } }
        fun arr(vararg values: String) = buildJsonArray { values.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
        // AppTools.share_to_app passes `paths` straight to canonicalFile + FileProvider; without
        // this entry protectedHit returns null and the file's read grant leaks to the target app.
        assertTrue(ProtectedPaths.targetsOf("share_to_app", obj("paths" to arr("/sdcard/DCIM/a.jpg"))).contains("/sdcard/DCIM/a.jpg"))
    }

    // --- file_move App/shell view divergence: shell-view destination must be checked ---
    @Test fun `file_move checks shell-view destination when app view hides the folder`() {
        // Android 11+: the app view cannot see directories under Android/data|obb, so
        // `to.isDirectory` is false there -> intoFolder=false -> the old code only checked
        // `to` itself. The shell view (Shizuku) still sees the directory and writes to
        // `to/from.name`, which is the real landing spot and can hit a protected root.
        // Pin: user extends protection to a folder under Android/data; `to` is its ANCESTOR
        // (isProtected says false for ancestors), but the shell child `to/files` IS the root.
        val extended = ProtectedPaths.normalizeRoots(
            ProtectedPaths.DEFAULT + "Android/data/com.bank/files", root)
        val to = "/sdcard/Android/data/com.bank"
        val fromName = "files"
        // Old logic: checking `to` alone passes (an ancestor of the protected root).
        assertFalse(ProtectedPaths.isProtected(to, extended, root))
        // New logic: the shell-view landing spot collapses aliases and hits the root.
        val shellChild = ProtectedPaths.shellMoveChild(to, fromName, root)
        assertEquals("/storage/emulated/0/Android/data/com.bank/files", shellChild)
        assertTrue(ProtectedPaths.isProtected(shellChild, extended, root))
    }

    @Test fun `shellMoveChild folds alias and trailing slash, and does not over-block`() {
        assertEquals("/storage/emulated/0/Android/data/com.bank/files",
            ProtectedPaths.shellMoveChild("/sdcard/Android/data/com.bank/", "files", root))
        // A legitimate destination whose shell child is outside the list stays allowed.
        val extended = ProtectedPaths.normalizeRoots(
            ProtectedPaths.DEFAULT + "Android/data/com.bank/files", root)
        assertFalse(ProtectedPaths.isProtected(
            ProtectedPaths.shellMoveChild("/sdcard/Download", "a.pdf", root), extended, root))
    }

    @Test fun `ss parses the same forms as Tool dot strs`() {
        fun obj(vararg pairs: Pair<String, kotlinx.serialization.json.JsonElement>) =
            buildJsonObject { pairs.forEach { (k, v) -> put(k, v) } }
        fun arr(vararg values: String) = buildJsonArray { values.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
        // share_to_app reads paths with Tool.strs(), which accepts a single string. The gate's ss()
        // used to accept only JsonArray, so a single string slipped past protectedHit entirely.
        assertTrue(ProtectedPaths.targetsOf("share_to_app", obj(
            "paths" to kotlinx.serialization.json.JsonPrimitive("/sdcard/DCIM/a.jpg"))).contains("/sdcard/DCIM/a.jpg"))
        // A mixed array with a non-primitive element used to make jsonPrimitive throw, and the
        // enclosing runCatching swallowed the whole call into an empty list. strs() keeps the valid
        // primitive and skips the non-primitive; ss() must do the same.
        val mixed = buildJsonArray {
            add(kotlinx.serialization.json.JsonPrimitive("/sdcard/DCIM/a.jpg"))
            add(buildJsonObject {})
            add(kotlinx.serialization.json.JsonPrimitive("/sdcard/Pictures/b.png"))
        }
        assertEquals(listOf("/sdcard/DCIM/a.jpg", "/sdcard/Pictures/b.png"),
            ProtectedPaths.targetsOf("share_to_app", obj("paths" to mixed)))
        // Normal array still works.
        assertTrue(ProtectedPaths.targetsOf("file_stat", obj("paths" to arr("/sdcard/DCIM"))).contains("/sdcard/DCIM"))
    }
}
