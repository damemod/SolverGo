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
