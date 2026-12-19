package io.github.jackwener.dsh.core.capability.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

/**
 * JVM unit tests for [LocalFs] — the app-private-home backend introduced for direction A.
 * No Android dependency: pure java.io. Focus is the containment boundary (no escape to dsh-home).
 */
class LocalFsTest {
    private lateinit var base: File
    private lateinit var fs: LocalFs

    @Before fun setUp() {
        base = File(System.getProperty("java.io.tmpdir"), "dsh-localfs-${System.nanoTime()}")
        base.mkdirs()
        fs = LocalFs(base.path)
    }

    @After fun tearDown() {
        base.deleteRecursively()
    }

    @Test fun resolvesTildeAndRelativeInsideBase() {
        val root = fs.resolve("~")
        assertNotNull(root)
        assertEquals(base.canonicalPath, root!!.canonicalPath)
        assertEquals(File(base, "a.txt").canonicalPath, fs.resolve("~/a.txt")!!.canonicalPath)
        assertEquals(File(base, "sub/b.txt").canonicalPath, fs.resolve("sub/b.txt")!!.canonicalPath)
    }

    @Test fun rejectsTraversalOutsideBase() {
        assertNull(fs.resolve("../outside"))
        assertNull(fs.resolve("../../etc/passwd"))
        assertNull(fs.resolve("~/../../outside"))
        assertNull(fs.resolve("sub/../../outside"))
    }

    @Test fun rejectsAbsolutePathOutsideBase() {
        // Unix 风格绝对路径在 Windows JVM 上不是绝对路径（/storage/... 会被当相对路径拼到 base 内），
        // 该断言只在非 Windows 上成立；Windows 上由下一行的平台绝对路径覆盖同一语义。
        if (!(System.getProperty("os.name") ?: "").lowercase().contains("win")) {
            assertNull(fs.resolve("/storage/emulated/0/DCIM/a.jpg"))
        }
        assertNull(fs.resolve(File(System.getProperty("java.io.tmpdir") ?: ".").absolutePath))
    }

    @Test fun writeReadStatRoundTrip() {
        fs.openWrite("~/notes.txt", append = false).use { it.write("hello".toByteArray(Charsets.UTF_8)) }
        fs.openRead("~/notes.txt").use { s ->
            assertEquals("hello", s.readBytes().toString(Charsets.UTF_8))
        }
        val e = fs.stat("~/notes.txt")
        assertNotNull(e)
        assertEquals(5L, e!!.size)
        assertFalse(e.dir)
    }

    @Test fun statMissingReturnsNull() {
        assertNull(fs.stat("~/missing.txt"))
    }

    @Test fun listAndWalkSeeNestedFiles() {
        fs.mkdirs("~/a/b")
        fs.openWrite("~/a/top.txt", append = false).use { it.write("x".toByteArray()) }
        fs.openWrite("~/a/b/deep.txt", append = false).use { it.write("y".toByteArray()) }
        assertTrue(fs.stat("~/a")!!.dir)
        val (all, more) = fs.list("~", recursive = true, limit = 100)
        assertFalse(more)
        assertTrue(all.any { it.first.endsWith("top.txt") })
        assertTrue(all.any { it.first.endsWith("deep.txt") })
        assertEquals(2, fs.walk("~", 100).size)
    }

    @Test fun listHonorsLimit() {
        repeat(5) { fs.openWrite("~/f$it.txt", append = false).use { it.write("x".toByteArray()) } }
        val (all, more) = fs.list("~", recursive = false, limit = 3)
        assertEquals(3, all.size)
        assertTrue(more)
    }

    @Test fun deleteRecursively() {
        fs.mkdirs("~/a/b")
        fs.openWrite("~/a/b/deep.txt", append = false).use { it.write("y".toByteArray()) }
        assertTrue(fs.delete("~/a").startsWith("deleted"))
        assertNull(fs.stat("~/a"))
    }

    @Test fun moveWithinBase() {
        fs.openWrite("~/from.txt", append = false).use { it.write("z".toByteArray()) }
        assertTrue(fs.move("~/from.txt", "~/to.txt", copy = false).startsWith("moved"))
        assertNull(fs.stat("~/from.txt"))
        assertNotNull(fs.stat("~/to.txt"))
    }

    @Test fun isRootOnlyForBase() {
        assertTrue(fs.isRoot("~"))
        assertFalse(fs.isRoot("~/sub"))
    }
}
