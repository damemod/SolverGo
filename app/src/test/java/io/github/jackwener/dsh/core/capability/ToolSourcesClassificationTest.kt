package io.github.jackwener.dsh.core.capability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Provenance classification guard for every built-in tool. A newly added tool forces an explicit
 * decision here instead of silently changing which results taint the turn's delegation state.
 * Classification is a two-signal rule: static [ToolSources.isUntrusted] selects tools whose results
 * can carry external prose, and [ToolSources.carriesUntrusted] checks the actual result content.
 */
class ToolSourcesClassificationTest {
    /** Frozen snapshot of ToolSet tool names; adding a tool requires updating this expectation. */
    private val allTools = setOf(
        "adb_op", "adb_shell", "alarm_set", "alarm_show", "app_guide", "app_info", "app_launch",
        "app_list", "app_note", "app_open_link", "app_send_intent", "archive_create", "archive_extract",
        "bluetooth_toggle", "brightness_set", "browser_back", "browser_click", "browser_open",
        "browser_read", "browser_screenshot", "browser_scroll", "browser_type", "calendar_add",
        "calendar_new_event", "calendar_read", "call_log_read", "clipboard_get", "clipboard_set",
        "contacts_search", "device_status", "dnd_set", "file_delete_confirm", "file_delete_probe",
        "file_list", "file_mkdir", "file_move", "file_read", "file_search", "file_stat", "file_write",
        "flashlight", "hand_to_user", "location_get", "media_control", "mobile_data_toggle",
        "notification_digest", "notification_dismiss", "notification_list", "notification_open",
        "notification_reply", "rule_create", "rule_delete", "rule_list", "rule_update",
        "screen_capture", "screen_key", "screen_read", "screen_scroll", "screen_set_wheel",
        "screen_swipe", "screen_tap", "screen_type", "screen_wait", "setting_get", "setting_put",
        "share_to_app", "sms_read", "sms_send", "sound_mode", "termux_run", "volume_set",
        "wifi_toggle", "read_untrusted",
    )

    private val externalReads = setOf(
        "adb_op", "adb_shell", "app_info", "app_list", "browser_back", "browser_click", "browser_open",
        "browser_read", "browser_screenshot", "browser_scroll", "browser_type", "calendar_read",
        "call_log_read", "clipboard_get", "contacts_search", "file_list", "file_read", "file_search",
        "file_stat", "notification_digest", "notification_list", "screen_capture", "screen_key", "screen_read", "screen_scroll",
        "screen_set_wheel", "screen_swipe", "screen_tap", "screen_type", "screen_wait", "sms_read",
        "termux_run", "read_untrusted",
    )

    @Test fun `declared tool names match the frozen provenance snapshot`() {
        val names = mutableSetOf<String>()
        File("src/main/java/io/github/jackwener/dsh/core/capability/tools").listFiles()
            ?.filter { it.isFile && it.extension == "kt" }.orEmpty().forEach { file ->
                val src = file.readText()
                names += Regex("""(?:ScreenTool|Tool)\("([a-z0-9_]+)"""").findAll(src).map { it.groupValues[1] }
                names += Regex("""const val NAME = "([a-z0-9_]+)"""").findAll(src).map { it.groupValues[1] }
            }
        names += "read_untrusted"
        assertEquals("A new tool must be classified in this test", allTools, names)
    }

    @Test fun `external-read classification is exact and source labels are closed`() {
        assertEquals(externalReads, allTools.filter { ToolSources.isUntrusted(it) }.toSet())
        val labels = setOf("local_structured", "local_notes", "external_media", "external_text")
        assertTrue(allTools.all { ToolSources.sourceOf(it) in labels })
    }
}
