package io.github.jackwener.dsh.core.capability

import org.junit.Assert.assertEquals
import org.junit.Test

/** 自家审批/快捷面板抢占焦点与审批等待期间换 App 的确定性守卫。 */
class ScreenFocusTest {
    private val self = "io.github.jackwener.dsh"

    @Test fun `a DSH window in front is never a valid target`() {
        assertEquals(ScreenFocus.Verdict.SELF_WINDOW, ScreenFocus.check(self, "com.pipepipe.app", self))
        assertEquals(ScreenFocus.Verdict.SELF_WINDOW, ScreenFocus.check(self, null, self))
    }

    @Test fun `another foreground app invalidates the target chosen from the last read`() {
        assertEquals(ScreenFocus.Verdict.CHANGED, ScreenFocus.check("com.other.app", "com.pipepipe.app", self))
        assertEquals(ScreenFocus.Verdict.OK, ScreenFocus.check("com.pipepipe.app", "com.pipepipe.app", self))
        assertEquals(ScreenFocus.Verdict.OK, ScreenFocus.check("com.pipepipe.app", null, self))
    }

    @Test fun `unknown foreground is not guessed`() {
        assertEquals(ScreenFocus.Verdict.OK, ScreenFocus.check(null, "com.pipepipe.app", self))
    }
}
