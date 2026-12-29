package io.github.jackwener.dsh.core.capability

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.Display
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.platform.ControlMode
import io.github.jackwener.dsh.core.platform.DeviceShell
import io.github.jackwener.dsh.core.platform.DshUi
import io.github.jackwener.dsh.service.DshAccessibilityService
import io.github.jackwener.dsh.service.ScreenSnapshot
import kotlinx.coroutines.delay
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one place that resolves the selected control channel into a concrete screen backend.
 * [ScreenTools] and structured `adb_op` screen operations both go through it, so the channel
 * preference, self-panel guard, foreground lookup, structure fallback and screenshot capture
 * cannot drift apart.
 */
@Singleton
class ScreenAccess @Inject constructor(
    @ApplicationContext private val context: Context,
    private val deviceShell: DeviceShell,
    private val agent: AgentScreen,
    private val shellUi: ShellUiReader,
    private val settings: SettingsRepository,
) {
    data class Structure(val snap: ScreenSnapshot, val via: String)
    data class Outcome(val structure: Structure?, val error: String? = null)

    /** Why the last [structure] / [capture] produced nothing; for an honest model-facing error. */
    @Volatile var lastError: String? = null
        private set

    fun mode(): ControlMode = settings.currentCached()?.controlMode ?: ControlMode.Auto

    /**
     * A selected explicit channel never silently falls back: report why it cannot run and let the
     * user switch channels. Auto keeps the product priority chain.
     */
    suspend fun channelError(): String? = when (mode()) {
        ControlMode.Shizuku, ControlMode.Adb -> if (deviceShell.available()) null else
            "The selected ${mode().id} control channel is not ready (${deviceShell.reason()}). " +
                "Set it up or switch the control channel in DSH → Settings → Phone control; nothing was read or tapped."
        ControlMode.Accessibility -> if (DshAccessibilityService.instance != null) null else
            "The selected accessibility control channel is not connected. Enable DSH's accessibility service or switch the control channel in Settings → Phone control; nothing was read or tapped."
        ControlMode.Auto -> null
    }

    /**
     * Moves DSH's own approval/quick panel Activity out of the way before a screen call — never while
     * the user is typing, where backgrounding would dismiss the IME and pull them out of the app.
     */
    suspend fun hideSelf() {
        if (!DshUi.isUserTyping && DshUi.isForeground()) {
            DshUi.hideForScreenAction()
            delay(150)
        }
    }

    suspend fun foreground(displayId: Int): String? = when (mode()) {
        ControlMode.Accessibility -> a11yForeground(displayId)
        ControlMode.Shizuku, ControlMode.Adb -> shellForeground(displayId)
        ControlMode.Auto -> a11yForeground(displayId) ?: shellForeground(displayId)
    }

    private suspend fun a11yForeground(displayId: Int): String? =
        runCatching { DshAccessibilityService.instance?.packageOn(displayId) }.getOrNull()
            ?: runCatching { DshAccessibilityService.instance?.snapshot(displayId)?.packageName }.getOrNull()

    private suspend fun shellForeground(displayId: Int): String? =
        runCatching { if (displayId == Display.DEFAULT_DISPLAY) deviceShell.foregroundPackage() else null }.getOrNull()
            ?: runCatching { agent.tasks().firstOrNull { it.displayId == displayId }?.packageName }.getOrNull()

    /**
     * Structural read with the selected channel: accessibility tree, or shell `uiautomator`
     * (the main display uses the smaller single-display classic dump; a background agent screen
     * uses `--windows` filtered on-device to [displayId]). Never a silent switch to another
     * display. Returns an empty hierarchy (not null) for a genuinely blank accessibility screen
     * so OCR can still be tried by the caller.
     */
    suspend fun structure(displayId: Int, fresh: Boolean): Outcome {
        var hiddenSelf = false
        var forceFresh = fresh
        val mode = mode()
        while (true) {
            val a11y = DshAccessibilityService.instance
            val a11ySnap = if (mode.a11yScreen) a11y?.let { runCatching { it.snapshot(displayId) }.getOrNull() } else null
            if (a11ySnap != null && a11ySnap.packageName == context.packageName && !hiddenSelf && !DshUi.isUserTyping) {
                hiddenSelf = true
                DshUi.hideForScreenAction()
                delay(200)
                continue
            }
            if (a11ySnap != null && (a11ySnap.elements.isNotEmpty() || a11ySnap.packageName != null)) {
                lastError = null
                return Outcome(Structure(a11ySnap, "accessibility"))
            }
            val a11yEmpty = a11ySnap != null && a11ySnap.elements.isEmpty() && a11ySnap.packageName == null
            if (mode.shellScreen) {
                val out = shellUi.read(displayId, forceFresh)
                val parsed = out.dump
                if (parsed != null) {
                    if (parsed.packageName == context.packageName && !hiddenSelf && !DshUi.isUserTyping) {
                        hiddenSelf = true
                        shellUi.invalidate(displayId)
                        forceFresh = true
                        DshUi.hideForScreenAction()
                        delay(200)
                        continue
                    }
                    lastError = null
                    return Outcome(Structure(ScreenSnapshot(displayId, parsed.packageName, parsed.elements, emptyList()), "shell uiautomator"))
                }
                if (out.error != null) lastError = if (a11yEmpty && displayId != Display.DEFAULT_DISPLAY)
                    "accessibility has no window on display $displayId (the background screen may not be exposed to accessibility); ${out.error}"
                else out.error
            }
            if (a11ySnap != null) {
                lastError = null
                return Outcome(Structure(a11ySnap, "accessibility"))
            }
            if (lastError == null) lastError = "no structural read channel is available in ${mode.id} mode"
            return Outcome(null, lastError)
        }
    }

    /** Screenshot for OCR/effect readback, following the same channel as [structure]. */
    suspend fun screenshot(t: ScreenTarget): Bitmap? = capture(t).bitmap

    /**
     * Screenshot capture with the selected channel. A background-screen frame comes from
     * AgentScreen (Shizuku), the main screen from shell capture (`captureMainDisplay` / ADB
     * `screencap -p`) and/or the accessibility screenshot according to the mode.
     */
    suspend fun capture(t: ScreenTarget): DshAccessibilityService.Capture {
        if (t.agent) {
            val bytes = agent.frame(t.displayId)
                ?: return DshAccessibilityService.Capture(null, null).also { lastError = "no frame from the agent screen yet" }
            return DshAccessibilityService.Capture(bytes.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }, null)
        }
        val mode = mode()
        var bmp: Bitmap? = null
        var errorCode: Int? = null
        if (mode.shellScreen) {
            // Full-size capture: a 1080 downscale on a wider main screen made OCR pixel coordinates
            // disagree with input/metrics coordinates.
            bmp = deviceShell.captureMain(0)?.let { runCatching { BitmapFactory.decodeByteArray(it, 0, it.size) }.getOrNull() }
        }
        if (bmp == null && mode.a11yScreen) {
            val a11y = DshAccessibilityService.instance
            if (a11y != null) {
                var shot = a11y.capture(t.displayId)
                if (shot.bitmap == null && shot.errorCode == ERROR_INTERVAL_TOO_SHORT) {
                    delay(1_100)
                    shot = a11y.capture(t.displayId)
                }
                errorCode = shot.errorCode
                bmp = shot.bitmap
            }
        }
        if (bmp == null && mode == ControlMode.Accessibility) lastError = "accessibility screenshot failed (error code ${errorCode ?: "unknown"})"
        if (bmp == null && mode != ControlMode.Accessibility) lastError = "no screenshot from the selected ${mode.id} channel"
        return DshAccessibilityService.Capture(bmp, errorCode)
    }

    companion object {
        /** AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT. */
        const val ERROR_INTERVAL_TOO_SHORT = 3

        /**
         * Before Android 14 a FLAG_SECURE window is captured as pure black. Dark UIs are near-black
         * but not uniformly zero, so require every sample on a fine grid to be (almost) exactly black.
         */
        fun isBlank(bmp: Bitmap): Boolean {
            for (y in 0 until 32) for (x in 0 until 32) {
                val p = bmp.getPixel(x * (bmp.width - 1) / 31, y * (bmp.height - 1) / 31)
                if ((p shr 16 and 0xff) + (p shr 8 and 0xff) + (p and 0xff) > 6) return false
            }
            return true
        }
    }
}
