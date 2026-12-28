package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.Risk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通知栏快捷批准的门槛（`NotificationApproval`）。
 *
 * 这条门槛是安全边界，不是便利开关：通知正文只给出完整、可信、可预验证的语义预览，
 * 且不可逆（dangerous）与外发（outward）仍必须打开卡片核对原文。
 */
class NotificationApprovalTest {
    private fun allows(risk: Risk, tool: String = "file_write", outward: Boolean = false, verifiable: Boolean = true,
                       confident: Boolean = true, truncated: Boolean = false, onceOnly: Boolean = false) =
        NotificationApproval.allowsQuickAnswer(tool, risk, outward, verifiable, confident, truncated, onceOnly)

    @Test fun `read and sensitive can be answered from the notification`() {
        assertTrue(allows(Risk.read))
        assertTrue(allows(Risk.sensitive))
    }

    @Test fun `verifiable non-outward writes can be answered from the notification`() {
        // The notification preview carries the same semantic summary (path, value, amount) as the
        // card, so a reversible write needs no screen-occluding activity just to press Allow once.
        assertTrue(allows(Risk.write))
    }

    @Test fun `dangerous and unverifiable calls always need the card`() {
        assertFalse(allows(Risk.dangerous))
        assertFalse(allows(Risk.write, verifiable = false))
        assertFalse(allows(Risk.read, confident = false))
        assertFalse(allows(Risk.write, truncated = true))
    }

    @Test fun `outward is excluded whatever its risk`() {
        // Egress is its own axis: data leaving the phone or going to another app must be seen in
        // full, even when the tool itself reads. This is the case a risk-only check would miss.
        for (risk in Risk.entries) {
            assertFalse("$risk outward", allows(risk, outward = true))
        }
    }

    @Test fun `a call that asks per-call once always needs the card`() {
        // High-impact adb operations and coordinate taps are judged once-only from their own
        // arguments; the notification never shows the command or the node it would act on.
        assertFalse(allows(Risk.write, tool = "adb_op", onceOnly = true))
        assertFalse(allows(Risk.read, tool = "adb_op", onceOnly = true))
    }

    @Test fun `screen operations never get a notification quick answer`() {
        // A notification cannot carry node identity, target semantics or the approval snapshot.
        for (tool in listOf("screen_tap", "screen_swipe", "screen_type", "screen_key")) {
            assertFalse("$tool quick answer", allows(Risk.write, tool = tool))
        }
    }

    @Test fun `the notification offers only allow-once and reject`() {
        // "Always allow for this conversation" is a decision about a scope; it must not be reachable
        // from a notification, where the scope cannot be shown.
        assertTrue(NotificationApproval.QuickAnswer.entries.toSet() ==
            setOf(NotificationApproval.QuickAnswer.AllowOnce, NotificationApproval.QuickAnswer.Reject))
    }
}
