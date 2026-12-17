package io.github.jackwener.dsh.core.platform

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import io.github.jackwener.dsh.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Batch 6 (#6): lock-screen privacy. Content-bearing notifications are VISIBILITY_PRIVATE and their
 * public version carries only the app name — never a conversation title, a rule name or a session
 * text. A card's quick-answer actions stay on the private notification, not on the public version.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
class NotificationPrivacyTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val nm get() = app.getSystemService(NotificationManager::class.java)

    @Before fun setUp() {
        Notifications.createChannels(app)
        nm.cancelAll()
    }

    private fun titleOf(n: Notification) = n.extras.getCharSequence(NotificationCompat.EXTRA_TITLE)?.toString()
    private fun textOf(n: Notification) = n.extras.getCharSequence(NotificationCompat.EXTRA_TEXT)?.toString()

    @Test fun `session notification is private and its public version shows only the app name`() {
        Notifications.postSession(app, Notifications.CHANNEL_ATTENTION, "s1", "整理下载目录", "等待审批：sms_send", requestKey = "req-1")
        val posted = nm.activeNotifications.first { it.tag == "s1" }.notification
        assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
        val pub = posted.publicVersion
        assertNotNull("public version must be set", pub)
        assertEquals(app.getString(R.string.app_name), titleOf(pub))
        assertTrue("public version must not carry the session text", textOf(pub).isNullOrEmpty())
        assertFalse("public version must not carry the conversation title", titleOf(pub)?.contains("整理下载目录") == true)
        // Quick-answer actions stay on the private notification only.
        assertEquals(2, posted.actions?.size ?: 0)
        assertTrue(pub.actions.isNullOrEmpty())
    }

    @Test fun `plain notification is private with app-name public version`() {
        Notifications.post(app, Notifications.CHANNEL_TASKS, 2001, "规则触发", "触发成功", null)
        val posted = nm.activeNotifications.first { it.id == 2001 }.notification
        assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
        assertEquals(app.getString(R.string.app_name), titleOf(posted.publicVersion))
    }

    @Test fun `group summary is private too`() {
        Notifications.postSession(app, Notifications.CHANNEL_TASKS, "s1", "A", "done")
        Notifications.postSession(app, Notifications.CHANNEL_TASKS, "s2", "B", "done")
        val summary = nm.activeNotifications.first { it.id == Notifications.ID_SESSIONS_SUMMARY }.notification
        assertEquals(Notification.VISIBILITY_PRIVATE, summary.visibility)
        assertEquals(app.getString(R.string.app_name), titleOf(summary.publicVersion))
    }

    @Test fun `deferred run notification does not expose the rule name on the lock screen`() {
        DeferredRuns.post(app, "s-run", "清理下载目录", 7L, "每日清理")
        val posted = nm.activeNotifications.first().notification
        assertEquals(Notification.VISIBILITY_PRIVATE, posted.visibility)
        val pub = posted.publicVersion
        assertEquals(app.getString(R.string.app_name), titleOf(pub))
        assertFalse(textOf(pub)?.contains("每日清理") == true)
    }
}
