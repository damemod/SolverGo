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
        // /storage/self/primary 是 /storage/emulated/0 的别名，必须归一到规范根
        // （SafRootRegistry 白名单判定依赖别名归一，绝不保留别名形式）。
        assertEquals("/storage/emulated/0/Music/a.mp3", ProtectedPaths.normalize("/storage/self/primary/Music/a.mp3", root))
    }

    @Test fun collapsesDotDot() {
        assertEquals("/mnt/Pictures", ProtectedPaths.normalize("/mnt/sdcard/../Pictures", root))
        assertTrue(ProtectedPaths.normalize("/sdcard/DCIM/../DCIM/a.jpg", root) == "/storage/emulated/0/DCIM/a.jpg")
    }

    @Test fun relativePathsUseExternalRoot() {
        assertEquals("/storage/emulated/0/DCIM/a.jpg", ProtectedPaths.normalize("DCIM/a.jpg", root))
    }
}
