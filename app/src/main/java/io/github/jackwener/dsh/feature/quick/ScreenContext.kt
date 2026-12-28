package io.github.jackwener.dsh.feature.quick

import android.graphics.Bitmap
import io.github.jackwener.dsh.core.capability.ScreenPrivacy

/** One-shot handoff of "what's on screen right now" to the quick panel's composer. */
object ScreenContext {
    @Volatile var packageName: String? = null; private set
    @Volatile var text: String? = null; private set
    @Volatile private var shot: Bitmap? = null

    fun set(pkg: String?, text: String?, shot: Bitmap?) {
        this.packageName = pkg
        this.text = text
        this.shot = shot
    }

    fun attachShot(bmp: Bitmap?) { shot = bmp }
    fun takeShot(): Bitmap? = shot.also { shot = null }

    fun fromAssist(text: String?, packageName: String?) { this.text = text; this.packageName = packageName }

    /**
     * The default-assistant path receives an AssistStructure from the system. Apply the same
     * per-app block list and regex redaction as the unified capture before the text can enter
     * a conversation; DSH's own screens are never used as context.
     */
    fun applyPrivacy(blocked: Set<String>, patterns: List<String>, patternsByApp: Map<String, List<String>>) {
        val pkg = packageName
        if (pkg == null || pkg.startsWith("io.github.jackwener.dsh") || ScreenPrivacy.isBlocked(pkg, blocked)) {
            clear()
            return
        }
        val effective = ScreenPrivacy.effectivePatterns(patterns, patternsByApp, pkg)
        text = ScreenPrivacy.redact(text, ScreenPrivacy.compile(effective))
    }

    fun clear() { text = null; packageName = null; shot = null }
}
