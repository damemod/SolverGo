package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Shell/bash semantic projection for approval cards: whole-command coverage, not first-token. */
class ShellSemanticTest {
    @Test fun `chained commands redirects and wrappers all appear`() {
        val p = ShellSemantic.project("cd /tmp && sudo rm -rf old > /sdcard/log.txt; echo done")
        assertEquals(listOf("cd", "rm", "echo"), p.actions)
        assertTrue("/tmp" in p.targets && "old" in p.targets)
        assertTrue("> /sdcard/log.txt" in p.destinations)
        assertTrue("sudo" in p.notes)
        assertFalse(p.truncated)
    }

    @Test fun `nested bash -c payload is unfolded instead of hidden`() {
        val p = ShellSemantic.project("bash -lc 'cd /data/local/tmp && sh -c \"rm -rf cache\"'")
        assertTrue("cd" in p.actions && "rm" in p.actions)
        assertTrue("cache" in p.targets)
    }

    @Test fun `pipes and env prefixes are projected`() {
        val p = ShellSemantic.project("FOO=1 ls /sdcard | grep -i note")
        assertTrue("ls" in p.actions && "grep (piped)" in p.actions)
        assertTrue("FOO=1" in p.assignments)
        assertTrue("/sdcard" in p.targets)
    }

    @Test fun `unclosed quotes and overlong commands are honestly marked truncated`() {
        assertTrue(ShellSemantic.project("echo 'unclosed").truncated)
        assertTrue(ShellSemantic.project("echo " + "a".repeat(2_000)).truncated)
    }

    @Test fun `changing a later segment changes the approval intent digest`() {
        val a = ApprovalIntent.project("adb_shell", """{"command":"cd /tmp && rm -rf a"}""")
        val b = ApprovalIntent.project("adb_shell", """{"command":"cd /tmp && rm -rf b"}""")
        assertFalse(a.digest() == b.digest())
        assertTrue(a.fields.any { it.key == ApprovalIntent.FieldKey.ACTION && it.value.contains("rm") })
    }
}
