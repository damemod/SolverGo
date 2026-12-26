package io.github.jackwener.dsh.core.session

/**
 * Semantic projection of shell/bash command strings for approval cards (pure, JVM-testable).
 *
 * A shell command is not one verb: `cd /tmp && rm -rf old > log` executes several distinct
 * operations, and `bash -lc '...'` hides a whole script behind one word. Projecting only the first
 * line or first token produces a card whose digest does not change when a later segment changes —
 * so a user could approve one command and a different one would execute under the same displayed
 * intent. This parser splits the whole command into segments, preserves operators and redirects,
 * unwraps nested `bash/sh -c` scripts to a bounded depth, and reports truncation honestly.
 */
object ShellSemantic {
    private val OPERATORS = listOf("&&", "||", ">>", "<<<", ">|", "2>>", "2>", "&>", "|", ";", "\n", "&", "<", ">")
    private val DELIMITERS = setOf("&&", "||", "|", ";", "\n", "&")
    private val REDIRECTS = setOf(">", ">>", "<", "2>", "2>>", "&>")
    private val WRAPPERS = setOf("sudo", "env", "command", "exec", "nohup", "time", "builtin", "doas")
    private val SHELLS = setOf("bash", "sh", "dash", "zsh", "ksh")
    private val DANGEROUS = Regex("(-[a-zA-Z]*[rfRF]| --delete|--no-preserve-root|--force|-force|--purge|--remove)")
    private const val MAX_SEGMENTS = 6
    private const val MAX_CHARS = 1200
    private const val MAX_DEPTH = 2

    data class Segment(
        val verb: String,
        val target: String? = null,
        val flags: List<String> = emptyList(),
        val redirect: String? = null,
        val operator: String? = null,
        val env: List<String> = emptyList(),
        val wrappers: List<String> = emptyList(),
    )

    data class Projection(
        val actions: List<String>,
        val targets: List<String>,
        val destinations: List<String>,
        val assignments: List<String>,
        val notes: List<String>,
        val truncated: Boolean,
    ) {
        fun summary(): String = actions.joinToString(" → ")
    }

    fun project(command: String): Projection {
        val clean = command.trim()
        if (clean.isEmpty()) return Projection(emptyList(), emptyList(), emptyList(), emptyList(), emptyList(), false)
        val notes = mutableListOf<String>()
        var truncated = clean.length > MAX_CHARS
        val source = if (truncated) clean.take(MAX_CHARS) else clean
        val segments = mutableListOf<Segment>()
        parse(source, 0, segments, notes) { truncated = true }
        if (segments.size > MAX_SEGMENTS) {
            truncated = true
            notes += "+${segments.size - MAX_SEGMENTS} more commands"
        }
        val shown = segments.take(MAX_SEGMENTS)
        val actions = shown.map { it.verb + if (it.operator == "|") " (piped)" else "" }.distinct()
        val targets = shown.mapNotNull { it.target }.distinct()
        val destinations = shown.mapNotNull { it.redirect }.distinct()
        val assignments = shown.flatMap { it.env }.distinct()
        if (shown.any { "sudo" in it.wrappers || it.verb == "sudo" }) notes += "sudo"
        if (shown.any { it.flags.any { f -> DANGEROUS.containsMatchIn(f) } }) notes += "destructive flags"
        if (shown.any { it.operator == "|" && it.verb in SHELLS }) notes += "pipe to shell"
        return Projection(actions, targets, destinations, assignments, notes.distinct(), truncated)
    }

    /** Split shell text into words and operators, honouring quotes and backslash escapes. */
    private fun tokenize(input: String, onUnterminated: () -> Unit): List<String> {
        val out = mutableListOf<String>()
        val buf = StringBuilder()
        var i = 0
        var quote: Char? = null
        fun flush() { if (buf.isNotEmpty()) { out += buf.toString(); buf.clear() } }
        while (i < input.length) {
            val c = input[i]
            if (quote != null) {
                if (quote == '"' && c == '\\' && i + 1 < input.length) {
                    buf.append(c).append(input[i + 1]); i += 2; continue
                }
                if (c == quote) quote = null
                buf.append(c); i++; continue
            }
            if (c == '\\' && i + 1 < input.length) {
                buf.append(c).append(input[i + 1]); i += 2; continue
            }
            if (c == '\'' || c == '"') { quote = c; buf.append(c); i++; continue }
            if (c == '$' && i + 1 < input.length && input[i + 1] == '\'') {
                quote = '\''; buf.append('$'); buf.append('\''); i += 2; continue
            }
            val op = OPERATORS.firstOrNull { input.startsWith(it, i) }
            if (op != null) {
                flush()
                out += op
                i += op.length
                continue
            }
            if (c.isWhitespace()) { flush(); i++; continue }
            buf.append(c); i++
        }
        if (quote != null) onUnterminated()
        flush()
        return out
    }

    private fun parse(
        source: String,
        depth: Int,
        sink: MutableList<Segment>,
        notes: MutableList<String>,
        onTruncated: () -> Unit,
    ) {
        val tokens = tokenize(source, onTruncated)
        var i = 0
        var nextOp: String? = null
        while (i < tokens.size) {
            val op = nextOp
            nextOp = null
            val words = mutableListOf<String>()
            val env = mutableListOf<String>()
            var redirect: String? = null
            while (i < tokens.size) {
                val word = tokens[i]
                if (word in DELIMITERS) { nextOp = word; i++; break }
                if (word in REDIRECTS) {
                    val dest = tokens.getOrNull(i + 1)?.takeIf { it !in OPERATORS }
                    if (dest != null) {
                        if (redirect != null) sink += Segment(verb = redirect.substringBefore(' '), redirect = redirect, operator = nextOp, env = env)
                        redirect = "$word $dest"
                        i += 2
                    } else i++
                    continue
                }
                if (words.isEmpty() && isAssignment(word)) { env += word; i++; continue }
                words += word
                i++
            }
            // A delimiter introduces the *following* command, so `|` marks `grep |` in `ls | grep`.
            if (words.isEmpty()) {
                if (redirect != null) sink += Segment(verb = redirect.substringBefore(' '), redirect = redirect, operator = op, env = env)
                continue
            }
            var wrappers = emptyList<String>()
            var verb = words[0]
            while (verb in WRAPPERS && words.size > 1) {
                wrappers += verb
                words.removeAt(0)
                verb = words[0]
            }
            val target = words.drop(1).firstOrNull { !it.startsWith("-") }
            val flags = words.drop(1).filter { it.startsWith("-") }
            sink += Segment(verb = verb, target = target, flags = flags, redirect = redirect, operator = op, env = env, wrappers = wrappers)
            val inner = if (verb in SHELLS && depth < MAX_DEPTH) {
                val flagIdx = words.indexOfFirst { it == "-c" || it == "-lc" || it == "-ec" }
                if (flagIdx >= 0) words.getOrNull(flagIdx + 1)?.let(::unquote) else null
            } else null
            if (inner != null) {
                if (inner.length > MAX_CHARS) onTruncated()
                parse(inner.take(MAX_CHARS), depth + 1, sink, notes, onTruncated)
            }
            if (verb in SHELLS && inner != null && depth >= MAX_DEPTH) notes += "nested script not unfolded"
        }
        if (nextOp != null) notes += "trailing operator $nextOp"
    }

    private fun isAssignment(word: String): Boolean =
        word.firstOrNull()?.isLetter() == true &&
            word.substringBefore('=').all { it.isLetterOrDigit() || it == '_' } && word.contains('=')

    private fun unquote(word: String): String {
        val t = word.trim()
        if (t.length >= 2 && ((t[0] == '\'' && t.last() == '\'') || (t[0] == '"' && t.last() == '"'))) {
            return t.substring(1, t.length - 1)
        }
        if (t.startsWith("$'") && t.endsWith("'")) return t.substring(2, t.length - 1)
        return t
    }
}
