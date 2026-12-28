package io.github.jackwener.dsh.feature.quick

import android.app.Activity
import android.content.Intent
import android.content.pm.ShortcutManager
import android.os.Bundle
import android.widget.Toast
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.jackwener.dsh.MainActivity
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.platform.ActivityStarts
import kotlinx.coroutines.launch

/**
 * App shortcuts (res/xml/shortcuts.xml, #82): 新会话, 语音任务, 发送当前屏幕 — on the launcher icon's
 * long-press and wherever the system offers an app's shortcuts (e.g. vivo's Quick action button → 打开应用服务).
 *
 * A no-display trampoline in a task of its own: the system starts a static shortcut's activity with
 * NEW_TASK | CLEAR_TASK, which aimed at MainActivity / QuickActivity would wipe their tasks. It forwards to
 * the floating ball's entry points instead. Having no window, it leaves the user's screen and its focus
 * untouched, so 发送当前屏幕 captures the app the user was in.
 */
class ShortcutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val app = applicationContext
        val action = intent?.action
        when (action) {
            ACTION_NEW -> startDirect(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_NEW_SESSION, true))
            ACTION_VOICE -> startDirect(Intent(this, QuickActivity::class.java).putExtra(QuickActivity.EXTRA_VOICE, true))
            ACTION_SCREEN -> ProcessLifecycleOwner.get().lifecycleScope.launch {
                val ep = EntryPointAccessors.fromApplication(app, ShortcutSettingsEntryPoint::class.java)
                val out = ep.quickCapture().capture()
                if (out.ok) {
                    ActivityStarts.start(app, Intent(app, QuickActivity::class.java).putExtra(QuickActivity.EXTRA_SCREEN, true))
                } else {
                    val msg = when (out.failure) {
                        QuickScreenCapture.Failure.Protected -> R.string.ball_screen_protected
                        QuickScreenCapture.Failure.RedactionFailed -> R.string.ball_screen_redaction_failed
                        QuickScreenCapture.Failure.ChannelUnavailable -> R.string.ball_screen_channel_unavailable
                        else -> R.string.ball_screen_unavailable
                    }
                    Toast.makeText(app, msg, Toast.LENGTH_SHORT).show()
                    if (out.failure != QuickScreenCapture.Failure.Protected) startDirect(Intent(app, QuickActivity::class.java))
                }
            }
        }
        // Launchers rank an app's shortcuts by use.
        SHORTCUT_IDS[action]?.let { id -> runCatching { getSystemService(ShortcutManager::class.java)?.reportShortcutUsed(id) } }
        // Theme.NoDisplay: finish before onResume.
        finish()
    }

    private fun startDirect(target: Intent) {
        val i = Intent(target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { startActivity(i) }.onFailure { ActivityStarts.start(applicationContext, i) }
    }

    companion object {
        const val ACTION_NEW = "io.github.jackwener.dsh.shortcut.NEW_SESSION"
        const val ACTION_VOICE = "io.github.jackwener.dsh.shortcut.VOICE"
        const val ACTION_SCREEN = "io.github.jackwener.dsh.shortcut.SEND_SCREEN"

        /** Action → android:shortcutId in res/xml/shortcuts.xml. */
        val SHORTCUT_IDS = mapOf(ACTION_NEW to "new_session", ACTION_VOICE to "voice_task", ACTION_SCREEN to "send_screen")
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ShortcutSettingsEntryPoint {
    fun quickCapture(): QuickScreenCapture
}
