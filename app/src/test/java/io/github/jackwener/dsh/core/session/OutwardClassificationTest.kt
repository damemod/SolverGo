package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Deterministic outward-egress classification for approval; regressions on either direction fail here. */
class OutwardClassificationTest {
    @Test fun `point-to-point and free-form shell channels are always outward`() {
        listOf("sms_send", "notification_reply", "share_to_app", "clipboard_set", "notification_open",
            "adb_shell", "termux_run").forEach { tool ->
            assertTrue("$tool must stay outward", OutwardClassification.isOutward(tool, "{}"))
        }
    }

    @Test fun `browser_type is outward only when submitting`() {
        assertFalse(OutwardClassification.isOutward("browser_type", """{"id":"q","text":"abc"}"""))
        assertTrue(OutwardClassification.isOutward("browser_type", """{"id":"q","text":"abc","submit":true}"""))
    }

    @Test fun `screen_type is outward only when submitting`() {
        assertFalse(OutwardClassification.isOutward("screen_type", """{"text":"abc"}"""))
        assertTrue(OutwardClassification.isOutward("screen_type", """{"text":"abc","submit":true}"""))
    }

    @Test fun `explicit send intents and schemes are outward`() {
        assertTrue(OutwardClassification.isOutward("app_send_intent",
            """{"action":"android.intent.action.SEND","type":"text/plain"}"""))
        assertTrue(OutwardClassification.isOutward("app_send_intent",
            """{"action":"android.intent.action.VIEW","data":"mailto:a@example.com"}"""))
        assertTrue(OutwardClassification.isOutward("app_send_intent",
            """{"action":"android.intent.action.DIAL","data":"tel:10086"}"""))
        assertFalse(OutwardClassification.isOutward("app_send_intent",
            """{"action":"android.settings.BLUETOOTH_SETTINGS"}"""))
    }

    @Test fun `ordinary reads and writes stay local`() {
        assertFalse(OutwardClassification.isOutward("file_write", """{"path":"a.txt","content":"hi"}"""))
        assertFalse(OutwardClassification.isOutward("browser_click", """{"id":"b1"}"""))
        assertFalse(OutwardClassification.isOutward("app_launch", """{"package":"com.example.app"}"""))
    }
}
