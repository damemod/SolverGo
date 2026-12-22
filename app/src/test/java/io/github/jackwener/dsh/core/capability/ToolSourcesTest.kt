package io.github.jackwener.dsh.core.capability

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolSourcesTest {
    @Test fun `external-content tools are treated as untrusted and pure device tools are not`() {
        assertTrue(ToolSources.isUntrusted("file_read"))
        assertFalse(ToolSources.isUntrusted("file_write"))
        assertTrue(ToolSources.isUntrusted("screen_read"))
        assertTrue(ToolSources.isUntrusted("screen_tap"))
        assertTrue(ToolSources.isUntrusted("browser_read"))
        assertTrue(ToolSources.isUntrusted("notification_list"))
        assertFalse(ToolSources.isUntrusted("notification_dismiss"))
        assertTrue(ToolSources.isUntrusted("app_list"))
        assertFalse(ToolSources.isUntrusted("device_status"))
        assertFalse(ToolSources.isUntrusted("setting_put"))
        assertFalse(ToolSources.isUntrusted("rule_create"))
    }
}
