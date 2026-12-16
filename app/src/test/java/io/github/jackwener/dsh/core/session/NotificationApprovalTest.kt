package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.Risk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 通知栏快捷批准的门槛（`NotificationApproval`）。
 *
 * 这条门槛是安全边界，不是便利开关：通知上的按钮看不到命令、路径、金额和外发对象，
 * 所以只有「后果可逆、判错的代价低」的读类审批才允许一键放行。
 */
class NotificationApprovalTest {

    @Test fun `read and sensitive can be answered from the notification`() {
        assertTrue(NotificationApproval.allowsQuickAnswer(Risk.read, outward = false))
        assertTrue(NotificationApproval.allowsQuickAnswer(Risk.sensitive, outward = false))
    }

    @Test fun `write and dangerous always need the card`() {
        // A write changes a file or a setting; a dangerous tool is irreversible (delete, send a
        // message, change a system setting). Neither may be allowed with one tap on a notification
        // that shows only a tool name.
        assertFalse(NotificationApproval.allowsQuickAnswer(Risk.write, outward = false))
        assertFalse(NotificationApproval.allowsQuickAnswer(Risk.dangerous, outward = false))
    }

    @Test fun `outward is excluded whatever its risk`() {
        // Egress is its own axis: data leaving the phone or going to another app must be seen in
        // full, even when the tool itself reads. This is the case a risk-only check would miss.
        for (risk in Risk.entries) {
            assertFalse("$risk outward", NotificationApproval.allowsQuickAnswer(risk, outward = true))
        }
    }

    @Test fun `the notification offers only allow-once and reject`() {
        // "Always allow for this conversation" is a decision about a scope; it must not be reachable
        // from a notification, where the scope cannot be shown.
        assertTrue(NotificationApproval.QuickAnswer.entries.toSet() ==
            setOf(NotificationApproval.QuickAnswer.AllowOnce, NotificationApproval.QuickAnswer.Reject))
    }
}
