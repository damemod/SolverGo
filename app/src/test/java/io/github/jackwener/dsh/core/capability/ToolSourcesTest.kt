package io.github.jackwener.dsh.core.capability

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolSourcesTest {
    private fun result(text: String) = ToolResult(true, listOf(Content.Text(text)))

    @Test
    fun localStructuredAndNotesDoNotTaint() {
        assertFalse(ToolSources.carriesUntrusted("location_get", result("""{"lat":1.0}""")))
        assertFalse(ToolSources.carriesUntrusted("app_note", result("""{"action":"list"}""")))
        assertFalse(ToolSources.carriesUntrusted("app_guide", result("ok")))
    }

    @Test
    fun adbOpWithTextOutputIsUntrusted() {
        assertTrue(ToolSources.carriesUntrusted("adb_op", result("com.example")))
        assertFalse(ToolSources.carriesUntrusted("adb_op", result("(no readable elements; try screen_capture, or screen_read with ocr: true)")))
    }

    private fun args(op: String) = kotlinx.serialization.json.buildJsonObject {
        put("op", kotlinx.serialization.json.JsonPrimitive(op))
    }

    @Test
    fun adbOpScalarQueriesNarrowTaintWithoutBypass() {
        assertFalse("bounded scalar system facts do not taint",
            ToolSources.carriesUntrusted("adb_op", result("exit 0\n16"), args("GETPROP")))
        assertFalse("boolean setting value does not taint",
            ToolSources.carriesUntrusted("adb_op", result("exit 0\n1"), args("SETTINGS_GET")))
        assertTrue("prose even from a scalar query taints",
            ToolSources.carriesUntrusted("adb_op", result("exit 0\nMy Phone"), args("SETTINGS_GET")))
        assertTrue("URL-looking value taints",
            ToolSources.carriesUntrusted("adb_op", result("exit 0\nhttps://evil.example/a"), args("GETPROP")))
        assertTrue("dumpsys output taints even when short",
            ToolSources.carriesUntrusted("adb_op", result("exit 0\n16"), args("DUMPSYS")))
        assertTrue("missing op fails closed",
            ToolSources.carriesUntrusted("adb_op", result("exit 0\n16")))
        assertTrue("unknown op fails closed",
            ToolSources.carriesUntrusted("adb_op", result("exit 0\n16"), args("UNKNOWN")))
        assertTrue("oversized scalar output fails closed",
            ToolSources.carriesUntrusted("adb_op", result("exit 0\n" + List(9) { "1" }.joinToString("\n")), args("GETPROP")))
    }

    @Test
    fun screenTapsNodeOnlyDoNotTaintButReadsDo() {
        assertFalse(ToolSources.carriesUntrusted("screen_tap", result("Tapped at 120,340")))
        assertTrue(ToolSources.carriesUntrusted("screen_read", result("com.example")))
        assertTrue(ToolSources.carriesUntrusted("screen_ocr", result("hello")))
        assertTrue(ToolSources.carriesUntrusted("screen_tap", result("Element e3[10,20] class=android.widget.Button text=Pay")))
    }

    @Test
    fun shellRemainsUntrusted() {
        assertTrue(ToolSources.carriesUntrusted("adb_shell", result("dumpsys activity top")))
        assertTrue(ToolSources.carriesUntrusted("termux_run", result("ls")))
    }
}
