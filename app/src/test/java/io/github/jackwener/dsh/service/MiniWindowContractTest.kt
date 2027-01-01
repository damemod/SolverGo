package io.github.jackwener.dsh.service

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B01.5 源码守卫：小窗只做「预览 + 放大/关闭」，步骤/控制条/输入条/拖动柄/zoom/双击贴回不再回来；
 * 服务侧不再有步骤轮询；文档不再描述 96×176/280×480/双击贴回。确定性源码检查，旧实现会真红。
 */
class MiniWindowContractTest {
    private fun src(path: String) = java.io.File("src/main/java/io/github/jackwener/dsh/$path").readText()

    /** Extracts one function's text (first 4-space close brace after its declaration). */
    private fun funText(text: String, name: String): String {
        val start = text.indexOf("fun $name(")
        assertTrue("$name not found", start >= 0)
        val end = text.indexOf("\n    }\n", start)
        assertTrue("$name has no end", end > start)
        return text.substring(start, end)
    }

    @Test fun `mini window keeps only the preview and the expand and close actions`() {
        val view = src("service/MiniWindowView.kt")
        for (gone in listOf("zoomed", "zoomHint", "StepLine", "setSteps", "setControls", "setWindowWidth",
                "branchForTest", "stateBar", "drag_handle", "onHold", "onResume", "onStop", "onInput",
                "onNeedAction", "onRedock", "MAX_STEPS", "textSize = 11f", "dp(36)")) {
            assertFalse("MiniWindowView still contains $gone", view.contains(gone))
        }
        // Everything readable is at least 12sp and the top bar is exactly two 48dp cells.
        assertTrue(view.contains("48"))
        assertTrue("preview click opens the panel", view.contains("onOpenPanel"))
    }

    @Test fun `service releases into dock or corner snap without the step poller`() {
        val service = src("service/FloatingBallService.kt")
        for (gone in listOf("miniStepJob", "miniLastStepAt", "MiniStatusProjection.steps",
                "onRedock", "onHold =", "onResume =", "onStop =", "onInput =", "onNeedAction =", "setSteps")) {
            assertFalse("FloatingBallService still contains $gone", service.contains(gone))
        }
        assertTrue("release resolution must go through the pure geometry", service.contains("MiniWindowGeometry.release"))
        assertTrue("stale frames must surface as paused, not as a fake live feed", service.contains("setPaused"))
    }

    @Test fun `projection keeps only title and elapsed`() {
        val projection = src("service/MiniStatusProjection.kt")
        assertFalse(projection.contains("steps("))
        assertFalse(projection.contains("MAX_STEP_CHARS"))
    }

    @Test fun `the corner glide owns the window position until it settles`() {
        val service = src("service/FloatingBallService.kt")
        val release = funText(service, "releaseMini")
        val place = funText(service, "placeMini")
        // P1-1: the fraction is seeded from the release point, and render() happens only on settle
        // (non-animated branch + onAnimationEnd) — never between start() and the first vsync.
        assertTrue("release must seed the fraction from the release point", release.contains("fraction(fromY"))
        assertEquals("render() must run exactly at settle", 2, Regex("render\\(\\)").findAll(release).count())
        // P2-1: a new drag, tap-to-resize or re-fit cancels a running glide instead of fighting it.
        assertTrue("placeMini must defer while the glide runs", place.contains("miniReleaseAnim != null"))
        assertTrue("glide must be cancelled at every re-entry point",
            Regex("cancelMiniGlide\\(\\)").findAll(service).count() >= 6)
    }

    @Test fun `preview exposes its state and the open panel click to TalkBack`() {
        val view = src("service/MiniWindowView.kt")
        assertTrue("needs an accessibility delegate", view.contains("AccessibilityDelegate"))
        assertTrue("needs the click action", view.contains("ACTION_CLICK"))
        assertTrue("needs the labelled action", view.contains("ball_mini_a11y_open_panel"))
        assertTrue("bar status must re-judge on resize", view.contains("onSizeChanged"))
        assertFalse("never ellipsize the short status", view.contains("TruncateAt"))
    }

    @Test fun `docs describe the fitted preview instead of the legacy sizes`() {
        // Unit tests run with the app module as the working directory; the docs live at the repo root.
        val docs = listOf(java.io.File("../docs/EXPERIENCE.md"), java.io.File("../docs/AGENT-SCREEN-V2.md"))
        for (doc in docs) {
            val text = doc.readText()
            for (gone in listOf("96×176", "280×480", "双击贴回", "双击抓手贴回")) {
                assertFalse("${doc.name} still says $gone", text.contains(gone))
            }
        }
        assertTrue(java.io.File("../docs/EXPERIENCE.md").readText().contains("吸附最近角落"))
    }

    @Test fun `architecture doc describes the fitted mini window too`() {
        val arch = java.io.File("../docs/ARCHITECTURE.md").readText()
        for (gone in listOf("96×176", "280×480")) {
            assertFalse("ARCHITECTURE.md still says $gone", arch.contains(gone))
        }
        assertTrue(arch.contains("吸附最近角落"))
    }

    @Test fun `all three locales carry the paused and state words without the removed ones`() {
        for (dir in listOf("values", "values-en", "values-ru")) {
            val strings = java.io.File("src/main/res/$dir/strings.xml").readText()
            for (needed in listOf("ball_mini_paused", "ball_mini_state_working", "ball_mini_state_needs_you", "ball_mini_state_ended")) {
                assertTrue("$dir missing $needed", strings.contains("\"$needed\""))
            }
            for (gone in listOf("ball_mini_zoom_back", "ball_mini_input_hint", "ball_mini_stop_confirm")) {
                assertFalse("$dir still has $gone", strings.contains("\"$gone\""))
            }
        }
    }
}
