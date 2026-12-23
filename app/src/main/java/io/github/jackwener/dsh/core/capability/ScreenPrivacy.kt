package io.github.jackwener.dsh.core.capability

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * D-1 screen privacy (pure, JVM-testable):
 * - per-package deny list: the screen tools refuse to read/capture/operate a blocked package;
 * - user-editable local regex redaction set applied to every model-facing screen text and to OCR
 *   lines (and, via ScreenOcr, to the matched boxes of screenshots).
 */
object ScreenPrivacy {
    const val REDACTED = "[REDACTED]"
    const val MAX_PATTERNS = 50
    const val MAX_PATTERN_LENGTH = 200

    fun isValidPattern(raw: String): Boolean {
        val p = raw.trim()
        if (p.isEmpty() || p.length > MAX_PATTERN_LENGTH) return false
        val regex = runCatching { Regex(p) }.getOrNull() ?: return false
        // Reject zero-width/empty matches: they can expand replacement text or match endlessly.
        return runCatching { !regex.containsMatchIn("") }.getOrDefault(false)
    }

    fun normalizePatterns(raw: Collection<String>): List<String> =
        raw.map { it.trim() }.filter(::isValidPattern).distinct().take(MAX_PATTERNS)

    fun compile(raw: Collection<String>): List<Regex> = normalizePatterns(raw).map { Regex(it) }

    /** Global rules plus the rules configured for [pkg]; the foreground app is the only app they narrow to. */
    fun effectivePatterns(global: List<String>, byApp: Map<String, List<String>>, pkg: String?): List<String> =
        (global + pkg?.let { byApp[it] }.orEmpty()).distinct()

    fun isBlocked(pkg: String?, blocked: Set<String>): Boolean =
        !pkg.isNullOrBlank() && pkg in blocked

    /**
     * Same privacy policy for every bridge call: checks packages named in the call's arguments
     * (including `adb_op`'s nested `args.package`) and the foreground package of a screen call.
     * Pure and JVM-testable; returns the first blocked package or null.
     */
    fun firstBlocked(args: JsonObject, foreground: String?, blocked: Set<String>): String? {
        if (blocked.isEmpty()) return null
        fun JsonObject.str(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
        val named = listOfNotNull(
            args.str("package"),
            args.str("app"),
            (args["args"] as? JsonObject)?.str("package"),
            foreground,
        )
        return named.firstOrNull { it in blocked }
    }

    /**
     * Foreground package from `dumpsys window` / `dumpsys activity activities` (uid-2000 shell fallback
     * when no accessibility tree is available). Best-effort: unknown output returns null rather than
     * guessing a package name.
     */
    fun foregroundFromDumpsys(output: String): String? {
        val focus = Regex("mCurrentFocus=Window\\{[^}]*?(?:u\\d+ )?([A-Za-z0-9_.:-]+)/").find(output)
            ?: Regex("mFocusedApp=.*?\\s([A-Za-z0-9_.:-]+)/[A-Za-z0-9_.$]+").find(output)
            ?: Regex("topResumedActivity=ActivityRecord\\{[^}]*?\\s([A-Za-z0-9_.:-]+)/").find(output)
        return focus?.groupValues?.get(1)?.takeIf { '.' in it }
    }

    fun redact(text: String?, regexes: List<Regex>): String? {
        val source = text ?: return null
        if (regexes.isEmpty()) return source
        var out: String = source
        for (r in regexes) out = r.replace(out, REDACTED)
        return out
    }

    fun redactLines(lines: List<OcrLine>, raw: Collection<String>): List<OcrLine> {
        val regexes = compile(raw)
        if (regexes.isEmpty()) return lines
        return lines.map { it.copy(text = redact(it.text, regexes) ?: it.text) }
    }

    /** Redacts every model-facing text fragment of a tool result; images keep their bytes unless the
     *  tool itself redacts them (ScreenTools/ScreenContext do so for screenshots). */
    fun redactResult(r: ToolResult, raw: Collection<String>): ToolResult {
        val regexes = compile(raw)
        if (regexes.isEmpty()) return r
        val content = r.content.map { c -> if (c is Content.Text) Content.Text(redact(c.text, regexes) ?: c.text) else c }
        return ToolResult(r.ok, content, r.errorCode, r.errorMessage?.let { redact(it, regexes) }, r.outcome, r.screen, r.card)
    }
}
