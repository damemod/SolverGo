package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.platform.DshUi
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * The screen-occlusion fix must not pull DSH to the background (dismissing the IME and ejecting the
 * user from the app) while they are typing, and an incoming approval card must not unmount the
 * editor. Regression guards: reverting either behaviour turns these red.
 */
class TypingOcclusionTest {
    @Test fun `typing flag is set by the composer and gate is honoured on every hide path`() {
        DshUi.setUserTyping(true)
        assertTrue(DshUi.isUserTyping)
        DshUi.setUserTyping(false)
        assertFalse(DshUi.isUserTyping)

        val screenAccess = File("src/main/java/io/github/jackwener/dsh/core/capability/ScreenAccess.kt").readText()
        assertTrue("hideSelf must not background DSH while typing",
            screenAccess.contains("if (!DshUi.isUserTyping && DshUi.isForeground())"))
        assertTrue("accessibility self-window hide must be gated",
            screenAccess.contains("a11ySnap.packageName == context.packageName && !hiddenSelf && !DshUi.isUserTyping"))
        assertTrue("shell self-window hide must be gated",
            screenAccess.contains("parsed.packageName == context.packageName && !hiddenSelf && !DshUi.isUserTyping"))

        val home = File("src/main/java/io/github/jackwener/dsh/feature/conversation/HomeScreen.kt").readText()
        assertTrue("composer focus must publish the typing flag",
            home.contains("DshUi.setUserTyping(focused, inputOwner)"))
        assertTrue("typing flag must be cleared when the composer leaves",
            home.contains("onDispose { io.github.jackwener.dsh.core.platform.DshUi.clearInput(inputOwner) }") &&
                home.contains("DshUi.setUserTyping(false, inputOwner)"))
        assertTrue("cards must not replace the composer",
            home.contains("Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp))") &&
                home.contains("val editorExpanded = expanded || composerFocused || !composer.isEmpty || cardShown"))
    }

    @Test fun `overlay and notification taps open the compact panel instead of the full app`() {
        val taps = File("src/main/java/io/github/jackwener/dsh/service/TapTarget.kt").readText()
        assertTrue(taps.contains("data class TapTarget(val sessionId: String? = null)"))
        val ball = File("src/main/java/io/github/jackwener/dsh/service/FloatingBallService.kt").readText()
        assertTrue("overlay taps must start QuickActivity",
            ball.contains("Intent(this, QuickActivity::class.java)") &&
                !ball.contains("Intent(this, MainActivity::class.java)"))
        val notifications = File("src/main/java/io/github/jackwener/dsh/core/platform/Notifications.kt").readText()
        assertTrue("notification taps must start QuickActivity",
            notifications.contains("Intent(context, QuickActivity::class.java)") &&
                !notifications.contains("Intent(context, MainActivity::class.java).putExtra(MainActivity.EXTRA_SESSION"))
    }
}
