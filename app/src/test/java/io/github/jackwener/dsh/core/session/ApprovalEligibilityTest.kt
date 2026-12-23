package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 裸坐标屏幕动作强制逐次审批：退回 Once/会话授权时断言会真红。 */
class ApprovalEligibilityTest {
    @Test fun `bare coordinate screen calls require once`() {
        assertTrue(ApprovalEligibility.requiresOnce("screen_tap", """{"x":120,"y":340}"""))
        assertTrue(ApprovalEligibility.requiresOnce("screen_swipe", """{"x1":1,"y1":2,"x2":3,"y2":4}"""))
        assertTrue(ApprovalEligibility.requiresOnce("screen_tap", """{"node":"e12","x":120,"y":340}"""))
    }

    @Test fun `structured targets and non-screen tools stay unchanged`() {
        assertFalse(ApprovalEligibility.requiresOnce("screen_tap", """{"node":"e12"}"""))
        assertFalse(ApprovalEligibility.requiresOnce("screen_scroll", """{"direction":"down"}"""))
        assertFalse(ApprovalEligibility.requiresOnce("adb_op", """{"op":"GETPROP","args":{"name":"x"}}"""))
        assertFalse(ApprovalEligibility.requiresOnce("adb_op", """{"op":"SETTINGS_GET","args":{"namespace":"system","key":"wifi_on"}}"""))
        assertFalse(ApprovalEligibility.requiresOnce("screen_tap", null))
        assertFalse(ApprovalEligibility.requiresOnce("screen_tap", "not-json"))
    }

    @Test fun `high impact adb_op operations require once`() {
        assertTrue(ApprovalEligibility.requiresOnce("adb_op", """{"op":"SETTINGS_PUT","args":{"namespace":"system","key":"wifi_on","value":"1"}}"""))
        assertTrue(ApprovalEligibility.requiresOnce("adb_op", """{"op":"AM_FORCE_STOP","args":{"package":"com.example.app"}}"""))
        assertTrue(ApprovalEligibility.requiresOnce("adb_op", """{"op":"APP_OPS_SET","args":{"package":"com.example.app","mode":"ignore"}}"""))
    }
}
