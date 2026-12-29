package io.github.jackwener.dsh.core.capability.tools

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM unit tests for shared-storage write egress classification (no Android API). */
class SharedStorageEgressTest {
    private val root = "/storage/emulated/0"

    @Test fun `relative shared-storage path is outward`() {
        // Was missed by the old args.contains("/sdcard") check.
        assertTrue(SharedStorageEgress.isOutward("file_write", """{"path":"Download/a.txt","content":"x"}""", root))
    }

    @Test fun `absolute shared-storage path is outward`() {
        assertTrue(SharedStorageEgress.isOutward("file_write", """{"path":"/sdcard/a.txt","content":"x"}""", root))
    }

    @Test fun `private-only path is not outward`() {
        assertFalse(SharedStorageEgress.isOutward("file_write", """{"path":"/sdcard/Android/data/com.x/a.txt","content":"x"}""", root))
    }

    @Test fun `Android-data mention in unrelated field does not mask a shared target`() {
        // Was the bypass: "/Android/data" anywhere marked the whole call private.
        assertTrue(SharedStorageEgress.isOutward("file_write",
            """{"path":"/sdcard/a.txt","content":"/Android/data secret"}""", root))
    }

    @Test fun `mixed move with one shared target is outward`() {
        assertTrue(SharedStorageEgress.isOutward("file_move",
            """{"items":[{"from":"/sdcard/Android/data/com.x/a","to":"/sdcard/shared/b"}]}""", root))
    }

    @Test fun `all-private move is not outward`() {
        assertFalse(SharedStorageEgress.isOutward("file_move",
            """{"items":[{"from":"/sdcard/Android/data/com.x/a","to":"/sdcard/Android/data/com.x/b"}]}""", root))
    }

    @Test fun `dotdot escape from private scope is outward`() {
        // Android/data/../a.png resolves to shared storage, not the private scope.
        assertTrue(SharedStorageEgress.isOutward("file_write",
            """{"path":"/sdcard/Android/data/../a.png","content":"x"}""", root))
    }

    @Test fun `mkdir relative shared paths are outward`() {
        assertTrue(SharedStorageEgress.isOutward("file_mkdir", """{"paths":["Download/new"]}""", root))
    }

    @Test fun `unparseable or missing args fail closed`() {
        assertTrue(SharedStorageEgress.isOutward("file_write", null, root))
        assertTrue(SharedStorageEgress.isOutward("file_write", "not-json", root))
        assertTrue(SharedStorageEgress.isOutward("archive_extract", "{}", root))
    }

    @Test fun `archive_extract without dest uses the sibling folder as target`() {
        // FileTools.archive_extract (line 547) defaults dest to File(archive.parent, archive.nameWithoutExtension).
        // A SHARED archive with no dest extracts into a SHARED sibling folder -> outward.
        assertTrue(SharedStorageEgress.isOutward("archive_extract",
            """{"archive":"/sdcard/in.zip"}""", root))
        // A PRIVATE archive with no dest extracts into a PRIVATE sibling -> not outward.
        assertFalse(SharedStorageEgress.isOutward("archive_extract",
            """{"archive":"/sdcard/Android/data/com.x/in.zip"}""", root))
        // An explicit private dest stays private regardless of the archive location.
        assertFalse(SharedStorageEgress.isOutward("archive_extract",
            """{"archive":"/sdcard/in.zip","dest":"/sdcard/Android/data/com.x/out"}""", root))
    }

    @Test fun `archive_extract default dest dotdot escape stays outward`() {
        // Regression (review nitpick): /sdcard/Android/./data/...zip resolves to the private
        // archive /sdcard/Android/data/...zip; its default dest ".." (nameWithoutExtension) then
        // canonicalizes to /sdcard/Android — shared storage. The old "directly classify the archive
        // path" implementation would have called this private and skipped confirmation.
        assertTrue(SharedStorageEgress.isOutward("archive_extract",
            """{"archive":"/sdcard/Android/./data/...zip"}""", root))
    }

    @Test fun `non-write tool is not outward`() {
        assertFalse(SharedStorageEgress.isOutward("file_read", """{"path":"/sdcard/a"}""", root))
    }

    @Test fun `write inside a user-granted SAF root is not outward`() {
        val granted = listOf("/storage/emulated/0/Documents/work")
        assertFalse(SharedStorageEgress.isOutward("file_write",
            """{"path":"/sdcard/Documents/work/a.txt","content":"x"}""", root, granted))
        // Whole-segment boundary: a sibling folder sharing the prefix stays outward.
        assertTrue(SharedStorageEgress.isOutward("file_write",
            """{"path":"/sdcard/Documents/workshop/a.txt","content":"x"}""", root, granted))
        // Escaping the granted root through '..' stays outward.
        assertTrue(SharedStorageEgress.isOutward("file_write",
            """{"path":"/sdcard/Documents/work/../other/a.txt","content":"x"}""", root, granted))
        // A move is covered only when every target stays in granted/private scope.
        assertFalse(SharedStorageEgress.isOutward("file_move",
            """{"items":[{"from":"/sdcard/Documents/work/a","to":"/sdcard/Documents/work/b"}]}""", root, granted))
        assertTrue(SharedStorageEgress.isOutward("file_move",
            """{"items":[{"from":"/sdcard/Documents/work/a","to":"/sdcard/Download/b"}]}""", root, granted))
    }
}
