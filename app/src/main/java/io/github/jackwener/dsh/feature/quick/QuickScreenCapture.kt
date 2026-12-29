package io.github.jackwener.dsh.feature.quick

import android.graphics.Bitmap
import android.view.Display
import io.github.jackwener.dsh.core.capability.ScreenAccess
import io.github.jackwener.dsh.core.capability.ScreenOcr
import io.github.jackwener.dsh.core.capability.ScreenPrivacy
import io.github.jackwener.dsh.core.capability.ScreenTarget
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.service.DshAccessibilityService
import io.github.jackwener.dsh.service.FloatingBallService
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The one screenshot pipeline for the quick panel: the floating ball's double tap, the launcher
 * shortcut and the panel's own context capture. It uses the same [ScreenAccess] channel, privacy
 * guards and protected-page checks as the agent's screen tools — no accessibility-only shortcut.
 */
@Singleton
class QuickScreenCapture @Inject constructor(
    private val screenAccess: ScreenAccess,
    private val ocr: ScreenOcr,
    private val settings: SettingsRepository,
) {
    enum class Failure { ChannelUnavailable, Blocked, Protected, RedactionFailed }

    data class Outcome(
        val shot: Bitmap? = null,
        val text: String? = null,
        val packageName: String? = null,
        val failure: Failure? = null,
        val reason: String? = null,
    ) {
        val ok: Boolean get() = failure == null && shot != null
    }

    /** Captures the main display without DSH's overlays, after the channel and privacy guards. */
    suspend fun capture(): Outcome {
        screenAccess.channelError()?.let { return Outcome(failure = Failure.ChannelUnavailable, reason = it) }
        val s = settings.current()
        return FloatingBallService.withoutOverlays {
            screenAccess.hideSelf()
            val pkg = screenAccess.foreground(Display.DEFAULT_DISPLAY)
            if (pkg == null || pkg.startsWith("io.github.jackwener.dsh") || ScreenPrivacy.isBlocked(pkg, s.screenBlocked)) {
                return@withoutOverlays Outcome(failure = Failure.Blocked)
            }
            val effective = ScreenPrivacy.effectivePatterns(s.screenRedactionPatterns, s.screenRedactionByApp, pkg)
            val raw = screenAccess.capture(ScreenTarget(Display.DEFAULT_DISPLAY, false))
            val bmp = raw.bitmap
            if (bmp == null || ScreenAccess.isBlank(bmp) || raw.errorCode == 6) {
                return@withoutOverlays Outcome(failure = Failure.Protected, reason = screenAccess.lastError)
            }
            // Always run the secret-label / regex check, even when the user configured no patterns.
            // Redaction OCR and the text read are independent, so run them together.
            val (safe, text) = coroutineScope {
                val safeDeferred = async { runCatching { ocr.redact(bmp, effective) }.getOrNull() }
                val textDeferred = async { readText(pkg, effective, s.screenBlocked) }
                safeDeferred.await() to textDeferred.await()
            }
            if (safe == null) return@withoutOverlays Outcome(failure = Failure.RedactionFailed)
            ScreenContext.set(pkg, text, safe)
            Outcome(safe, text, pkg)
        }
    }

    /** Text-only context for a plain panel summon; falls back to shell structure when a11y is absent. */
    suspend fun captureText(): String? {
        val s = settings.currentCached() ?: settings.current()
        val pkg = screenAccess.foreground(Display.DEFAULT_DISPLAY) ?: return null
        if (pkg.startsWith("io.github.jackwener.dsh") || ScreenPrivacy.isBlocked(pkg, s.screenBlocked)) return null
        val effective = ScreenPrivacy.effectivePatterns(s.screenRedactionPatterns, s.screenRedactionByApp, pkg)
        return readText(pkg, effective, s.screenBlocked).also { ScreenContext.set(pkg, it, null) }
    }

    private suspend fun readText(pkg: String, effective: List<String>, blocked: Set<String>): String? {
        if (ScreenPrivacy.isBlocked(pkg, blocked)) return null
        val a11y = DshAccessibilityService.instance
        val raw = if (a11y != null) runCatching { a11y.snapshot().text }.getOrNull()
            else structureText(screenAccess.structure(Display.DEFAULT_DISPLAY, fresh = false).structure?.snap)
        return raw?.take(8000)?.let { ScreenPrivacy.redact(it, ScreenPrivacy.compile(effective)) }
    }

}

private fun structureText(snap: io.github.jackwener.dsh.service.ScreenSnapshot?): String? =
    snap?.elements?.mapNotNull { it.text ?: it.desc }?.joinToString("\n")?.takeIf { it.isNotBlank() }
