package io.github.jackwener.dsh.core.capability.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** JVM unit tests for path normalization, still the basis of the SAF whitelist. */
class ProtectedPathsTest {
    private val root = "/storage/emulated/0"

    @Test fun normalizesStorageAliases() {
        assertEquals("/storage/emulated/0/DCIM", ProtectedPaths.normalize("/sdcard/DCIM", root))
        assertEquals("/storage/emulated/0/Pictures", ProtectedPaths.normalize("/mnt/sdcard/Download/../Pictures", root))
        assertEquals("/storage/self/primary/Music/a.mp3", ProtectedPaths.normalize("/storage/self/primary/Music/a.mp3", root))
    }

    @Test fun collapsesDotDot() {
        assertEquals("/mnt/Pictures", ProtectedPaths.normalize("/mnt/sdcard/../Pictures", root))
        assertTrue(ProtectedPaths.normalize("/sdcard/DCIM/../DCIM/a.jpg", root) == "/storage/emulated/0/DCIM/a.jpg")
    }

    @Test fun relativePathsUseExternalRoot() {
        assertEquals("/storage/emulated/0/DCIM/a.jpg", ProtectedPaths.normalize("DCIM/a.jpg", root))
    }
}
