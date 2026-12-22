package io.github.jackwener.dsh.core.capability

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

    fun isBlocked(pkg: String?, blocked: Set<String>): Boolean =
        !pkg.isNullOrBlank() && pkg in blocked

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
