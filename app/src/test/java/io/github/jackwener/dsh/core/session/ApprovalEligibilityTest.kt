package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertEquals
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
        assertTrue("unparseable screen args must fail closed", ApprovalEligibility.requiresOnce("screen_tap", null))
        assertTrue("unparseable screen args must fail closed", ApprovalEligibility.requiresOnce("screen_tap", "not-json"))
        assertTrue("unknown adb_op op must fail closed", ApprovalEligibility.requiresOnce("adb_op", """{"op":"NOPE"}"""))
    }

    @Test fun `high impact adb_op operations require once`() {
        assertTrue(ApprovalEligibility.requiresOnce("adb_op", """{"op":"SETTINGS_PUT","args":{"namespace":"system","key":"wifi_on","value":"1"}}"""))
        assertTrue(ApprovalEligibility.requiresOnce("adb_op", """{"op":"AM_FORCE_STOP","args":{"package":"com.example.app"}}"""))
        assertTrue(ApprovalEligibility.requiresOnce("adb_op", """{"op":"APP_OPS_SET","args":{"package":"com.example.app","mode":"ignore"}}"""))
    }

    @Test fun `adb_op op is normalized case-insensitively like CommandCatalog`() {
        // CommandCatalog.op uppercases the name, so a lowercase op must not bypass the once-only gate.
        assertTrue(ApprovalEligibility.requiresOnce("adb_op", """{"op":"settings_put","args":{"namespace":"system","key":"k","value":"1"}}"""))
        assertTrue(ApprovalEligibility.requiresOnce("adb_op", """{"op":"am_force_stop","args":{"package":"com.example.app"}}"""))
    }

    @Test fun `read-only adb_op operations are classified as read and high-impact writes as once`() {
        val base = io.github.jackwener.dsh.core.model.Risk.write
        assertEquals(io.github.jackwener.dsh.core.model.Risk.read,
            ApprovalEligibility.effectiveRisk("adb_op", """{"op":"GETPROP","args":{"name":"ro.build.version.release"}}""", base))
        assertEquals(io.github.jackwener.dsh.core.model.Risk.read,
            ApprovalEligibility.effectiveRisk("adb_op", """{"op":"dumpsys","args":{"service":"battery"}}""", base))
        assertEquals(io.github.jackwener.dsh.core.model.Risk.dangerous,
            ApprovalEligibility.effectiveRisk("adb_op", """{"op":"pm_clear","args":{"package":"com.example.app"}}""", base))
        assertTrue(ApprovalEligibility.requiresOnce("adb_op", """{"op":"pm_grant","args":{"package":"com.example.app","permission":"android.permission.CAMERA"}}"""))
        assertTrue(ApprovalEligibility.requiresOnce("adb_op", """{"op":"pm_clear","args":{"package":"com.example.app"}}"""))
        assertFalse(ApprovalEligibility.requiresOnce("adb_op", """{"op":"dumpsys","args":{"service":"battery"}}"""))
        assertFalse("fixed am start <package> matches app_launch, no per-call card",
            ApprovalEligibility.requiresOnce("adb_op", """{"op":"AM_START","args":{"package":"com.example.app"}}"""))
        assertTrue("component launch stays high impact",
            ApprovalEligibility.requiresOnce("adb_op", """{"op":"AM_START_COMPONENT","args":{"component":"com.example.app/.MainActivity"}}"""))
    }

    @Test fun `delegation is refused for untrusted turns, bad semantics and unverifiable tools`() {
        val args = """{"path":"/sdcard/a.txt","content":"hi"}"""
        assertTrue(ApprovalEligibility.canDelegate("file_write", args, io.github.jackwener.dsh.core.model.Risk.write,
            finalitySink = true, unrestricted = false, untrusted = false, semanticOk = true, preflightVerifiable = true))
        assertFalse("untrusted content read this turn must block a persistent grant",
            ApprovalEligibility.canDelegate("file_write", args, io.github.jackwener.dsh.core.model.Risk.write,
                finalitySink = true, unrestricted = false, untrusted = true, semanticOk = true, preflightVerifiable = true))
        assertFalse("an unprojectable card must not become a session grant",
            ApprovalEligibility.canDelegate("file_write", args, io.github.jackwener.dsh.core.model.Risk.write,
                finalitySink = true, unrestricted = false, untrusted = false, semanticOk = false, preflightVerifiable = true))
        assertFalse("a tool without a read interface must not become a session grant",
            ApprovalEligibility.canDelegate("file_write", args, io.github.jackwener.dsh.core.model.Risk.write,
                finalitySink = true, unrestricted = false, untrusted = false, semanticOk = true, preflightVerifiable = false))
        assertFalse("finality_sink=false cannot be delegated",
            ApprovalEligibility.canDelegate("file_write", args, io.github.jackwener.dsh.core.model.Risk.write,
                finalitySink = false, unrestricted = false, untrusted = false, semanticOk = true, preflightVerifiable = true))
    }

    @Test fun `adb_op session grants require canonical valid args`() {
        val good = """{"op":"GETPROP","args":{"name":"ro.build.version.release"}}"""
        assertTrue(ApprovalEligibility.canDelegate("adb_op", good,
            io.github.jackwener.dsh.core.model.Risk.read, finalitySink = true, unrestricted = false, untrusted = false,
            semanticOk = true, preflightVerifiable = true))
        val flat = """{"op":"GETPROP","name":"ro.build.version.release"}"""
        assertFalse("a flat call has no approval-unit scope and must not get a persistent grant",
            ApprovalEligibility.canDelegate("adb_op", flat,
                io.github.jackwener.dsh.core.model.Risk.read, finalitySink = true, unrestricted = false, untrusted = false,
                semanticOk = true, preflightVerifiable = true))
        val invalid = """{"op":"SETTINGS_GET","args":{}}"""
        assertFalse("an invalid nested call must not buy a grant before failing",
            ApprovalEligibility.canDelegate("adb_op", invalid,
                io.github.jackwener.dsh.core.model.Risk.read, finalitySink = true, unrestricted = false, untrusted = false,
                semanticOk = true, preflightVerifiable = true))
    }

    @Test fun `structured screen adb_op ops follow the screen once and risk rules`() {
        assertTrue(ApprovalEligibility.requiresOnce("adb_op", """{"op":"INPUT_TAP","args":{"x":"120","y":"340"}}"""))
        assertTrue(ApprovalEligibility.requiresOnce("adb_op", """{"op":"INPUT_SWIPE","args":{"x1":"1","y1":"2","x2":"3","y2":"4"}}"""))
        assertFalse(ApprovalEligibility.requiresOnce("adb_op", """{"op":"UI_DUMP","args":{}}"""))
        assertFalse(ApprovalEligibility.requiresOnce("adb_op", """{"op":"SCREENCAP","args":{}}"""))
        val base = io.github.jackwener.dsh.core.model.Risk.write
        assertEquals(io.github.jackwener.dsh.core.model.Risk.read,
            ApprovalEligibility.effectiveRisk("adb_op", """{"op":"UI_DUMP","args":{}}""", base))
        assertEquals(base,
            ApprovalEligibility.effectiveRisk("adb_op", """{"op":"INPUT_TAP","args":{"x":"1","y":"2"}}""", base))
    }
}
