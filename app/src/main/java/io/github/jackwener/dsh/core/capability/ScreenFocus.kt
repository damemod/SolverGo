package io.github.jackwener.dsh.core.capability

/**
 * Pure focus contract for screen tools: never inject a tap into DSH's own approval/quick panel,
 * and never act on an app other than the one the model last read. The Android side gets DSH out
 * of the way and reads the real foreground package; this function decides what to do with it.
 */
object ScreenFocus {
    enum class Verdict { OK, SELF_WINDOW, CHANGED }

    /**
     * [foreground] is the package that owns the display now, [expected] the package last shown to
     * the model (null when it has not read the screen yet), [self] DSH's own package.
     */
    fun check(foreground: String?, expected: String?, self: String): Verdict = when {
        foreground == null -> Verdict.OK
        foreground == self -> Verdict.SELF_WINDOW
        expected != null && expected != foreground -> Verdict.CHANGED
        else -> Verdict.OK
    }
}
