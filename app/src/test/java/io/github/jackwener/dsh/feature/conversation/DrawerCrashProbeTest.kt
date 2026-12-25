package io.github.jackwener.dsh.feature.conversation

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [36])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class DrawerCrashProbeTest {
    @Test fun `opening full drawer does not crash`() {
        val stop = mutableStateOf(DrawerStop.Closed)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            androidx.compose.runtime.CompositionLocalProvider(io.github.jackwener.dsh.core.designsystem.LocalReducedMotion provides true) {
            ProgressiveDrawer(stop = stop.value, onStopChange = { stop.value = it },
                drawerContent = { onClose ->
                    SessionDrawer(sessions = emptyList(), status = emptyMap(), currentId = "",
                        onNew = {}, onOpen = { _, _ -> }, onAutomation = {}, onSettings = {}, onClose = onClose,
                        onRename = { _, _ -> }, onPin = { _, _ -> }, onMute = { _, _ -> }, onArchive = { _, _ -> }, onDelete = {},
                        workspace = { WorkspaceSwitcher(null, emptyList(), emptyMap(), onSelect = {}, onManage = {}) })
                },
                railContent = { onExpand -> DrawerRail(onNew = {}, onSessions = onExpand, onAutomation = {}, onSettings = {}) }) {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize())
            }
            }
        }
        idle()
        stop.value = DrawerStop.Full
        idle()
    }
    private fun idle() = repeat(3) { ShadowLooper.idleMainLooper(); Thread.sleep(20) }
}
