package io.github.jackwener.dsh.feature.quick

import android.graphics.Bitmap
import io.github.jackwener.dsh.core.capability.ScreenOcr
import io.github.jackwener.dsh.core.capability.ScreenPrivacy
import io.github.jackwener.dsh.service.DshAccessibilityService
import io.github.jackwener.dsh.service.FloatingBallService

/** "What's on screen right now", captured at the moment the user summons the quick panel. */
object ScreenContext {
    @Volatile var packageName: String? = null; private set
    @Volatile var text: String? = null; private set
    /** Screenshot taken by a floating-ball double tap; handed to the panel's composer once. */
    @Volatile private var shot: Bitmap? = null

    fun attachShot(bmp: Bitmap?) { shot = bmp }
    fun takeShot(): Bitmap? = shot.also { shot = null }

    fun fromAssist(text: String?, packageName: String?) { this.text = text; this.packageName = packageName }

    /**
     * The default-assistant path receives an AssistStructure from the system. Apply the same
     * per-app block list and regex redaction as the accessibility capture before the text can enter
     * a conversation; DSH's own screens are never used as context.
     */
    fun applyPrivacy(blocked: Set<String>, patterns: List<String>, patternsByApp: Map<String, List<String>>) {
        val pkg = packageName
        if (pkg == null || pkg.startsWith("io.github.jackwener.dsh") || ScreenPrivacy.isBlocked(pkg, blocked)) {
            text = null
            packageName = null
            return
        }
        val effective = ScreenPrivacy.effectivePatterns(patterns, patternsByApp, pkg)
        text = ScreenPrivacy.redact(text, ScreenPrivacy.compile(effective))
    }

    /** Floating ball / tile path: read via accessibility, before our panel covers the screen. */
    fun captureFromAccessibility(blocked: Set<String> = emptySet(), patterns: List<String> = emptyList(),
                                 patternsByApp: Map<String, List<String>> = emptyMap()) {
        text = null; packageName = null
        val svc = DshAccessibilityService.instance ?: return
        runCatching { svc.snapshot() }.getOrNull()?.let {
            val pkg = it.packageName
            if (pkg != null && !pkg.startsWith("io.github.jackwener.dsh")) {
                if (ScreenPrivacy.isBlocked(pkg, blocked)) {
                    text = null; packageName = null
                } else {
                    text = ScreenPrivacy.redact(it.text.take(8000),
                        ScreenPrivacy.compile(ScreenPrivacy.effectivePatterns(patterns, patternsByApp, pkg)))
                    packageName = pkg
                }
            }
        }
    }

    /**
     * 发送当前屏幕 (floating-ball double tap, app shortcut): the screen's text and a screenshot without our
     * overlays, for the panel opened next with [QuickActivity.EXTRA_SCREEN]. False without the accessibility
     * service. Android 10 has no accessibility screenshot, and secure pages refuse one: the text still goes along.
     */
    suspend fun captureScreen(blocked: Set<String> = emptySet(), patterns: List<String> = emptyList(),
                              patternsByApp: Map<String, List<String>> = emptyMap()): Boolean {
        val a11y = DshAccessibilityService.instance ?: return false
        FloatingBallService.withoutOverlays {
            captureFromAccessibility(blocked, patterns, patternsByApp)
            val bmp = if (packageName == null) null else runCatching { a11y.capture().bitmap }.getOrNull()
            val effective = ScreenPrivacy.effectivePatterns(patterns, patternsByApp, packageName)
            val safe = if (bmp != null && effective.isNotEmpty()) runCatching { ScreenOcr().redact(bmp, effective) }.getOrNull() else bmp
            attachShot(safe)
        }
        return true
    }

    fun clear() { text = null; packageName = null; shot = null }
}
