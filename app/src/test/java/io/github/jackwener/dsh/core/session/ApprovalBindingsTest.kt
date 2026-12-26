package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 执行前审批绑定：非 read 调用缺绑定/空 digest 即拒（零信任），read 与规则 steps 保留无绑定放行。
 * 退回无绑定即放行时，前两条用例会真红。
 */
class ApprovalBindingsTest {
    private val bindings = ApprovalBindings(ttlMs = 60_000L)
    private val now = 1_000_000L

    @Test fun `non-read call without a binding is refused`() {
        val reason = bindings.verify("s", "c", "adb_shell", "abc", 1, now, requireBinding = true)
        assertTrue("missing binding must be refused: $reason", reason != null)
    }

    @Test fun `non-read call with an empty digest is refused`() {
        bindings.expect("s", "c", "adb_shell", "abc", 1, now)
        val reason = bindings.verify("s", "c", "adb_shell", null, 1, now, requireBinding = true)
        assertTrue("empty digest must be refused: $reason", reason != null)
    }

    @Test fun `read-only call without a binding passes`() {
        assertNull(bindings.verify("s", "c", "screen_read", "abc", 1, now, requireBinding = false))
    }

    @Test fun `matching binding is consumed once`() {
        bindings.expect("s", "c", "file_write", "abc", 1, now)
        assertNull(bindings.verify("s", "c", "file_write", "abc", 1, now, requireBinding = true))
        assertTrue("binding must be one-shot", bindings.verify("s", "c", "file_write", "abc", 1, now, requireBinding = true) != null)
    }

    @Test fun `generation and digest mismatches are refused`() {
        bindings.expect("s", "c", "file_write", "abc", 1, now)
        assertTrue(bindings.verify("s", "c", "file_write", "abc", 2, now, requireBinding = true) != null)
        bindings.expect("s", "c2", "file_write", "abc", 1, now)
        assertTrue(bindings.verify("s", "c2", "file_write", "def", 1, now, requireBinding = true) != null)
    }

    @Test fun `consent binding is kept with the one-shot approval`() {
        val intent = ApprovalIntent.project("sms_send", """{"to":"+8613800000000","body":"hello"}""")
        val consent = ApprovalIntent.binding(intent, "digest-1", now)
        bindings.expect("s", "c", "sms_send", "digest-1", 1, now, consent)
        assertNull(bindings.verify("s", "c", "sms_send", "digest-1", 1, now, requireBinding = true))
        assertTrue("binding must still be one-shot", bindings.verify("s", "c", "sms_send", "digest-1", 1, now, requireBinding = true) != null)
        assertTrue(consent.displayedIntentDigest == intent.digest() && consent.dispatchedArgsDigest == "digest-1")
    }

    @Test fun `local argument digest mismatch is refused`() {
        bindings.expect("s", "c", "file_write", "abc", 1, now, localDigest = "local-a")
        assertTrue("changed local arguments must be refused",
            bindings.verify("s", "c", "file_write", "abc", 1, now, requireBinding = true, localDigest = "local-b") != null)
        bindings.expect("s", "c2", "file_write", "abc", 1, now, localDigest = "local-a")
        assertNull(bindings.verify("s", "c2", "file_write", "abc", 1, now, requireBinding = true, localDigest = "local-a"))
    }

    @Test fun `binding without a local digest is refused for a write`() {
        bindings.expect("s", "c", "file_write", "abc", 1, now)
        assertTrue("legacy binding without local digest must not satisfy a write",
            bindings.verify("s", "c", "file_write", "abc", 1, now, requireBinding = true, localDigest = "local-a") != null)
    }
}
