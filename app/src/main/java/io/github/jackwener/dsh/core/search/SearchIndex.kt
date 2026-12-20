package io.github.jackwener.dsh.core.search

import androidx.sqlite.db.SupportSQLiteDatabase
import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import java.text.Normalizer
import java.util.Locale

/**
 * Search index rules shared by the migration backfill and the live event stream.
 *
 * Android's system SQLite has no JSON1 and no FTS5, so message text is extracted here in Kotlin
 * and stored as pre-tokenized FTS4 terms (`tokens`), while `text` stays unindexed for snippets.
 * CJK runs become bigrams (plus single-character unigrams for one-character queries); Latin words
 * become normalized words. Queries AND all generated terms so mixed-script and multi-word queries
 * do not depend on adjacency of differently-shaped tokens.
 *
 * The display rules mirror Projector: only human user prompts (not app continuations / steer
 * markers / replacement events) and non-empty assistant text blocks are searchable.
 */
object SearchIndex {
    /** Must stay equal to Projection.SURFACE_OP_KEY (guarded by SearchIndexTest). */
    internal const val SURFACE_OP_KEY = "_surfaceOp"

    /** Must stay equal to Projection.APP_PROMPT_PREFIX (guarded by SearchIndexTest). */
    internal const val APP_PROMPT_PREFIX = "[DSH] "

    data class IndexedEvent(val seq: Long, val type: String, val data: JsonObject)
    data class Entry(val sessionId: String, val seq: Long, val tokens: String, val text: String)

    private fun JsonElement?.str(): String? = (this as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.str(k: String): String? = this[k].str()
    private fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject

    /** Mirrors Projection.textOf: concatenated text blocks of a content array, or a plain string. */
    private fun contentText(content: JsonElement?): String = (content as? JsonArray)?.mapNotNull { b ->
        val o = b as? JsonObject ?: return@mapNotNull null
        if (o.str("type") == "text") o.str("text") else null
    }?.joinToString("\n")?.trim() ?: (content as? JsonPrimitive)?.contentOrNull.orEmpty()

    private fun isCjk(cp: Int): Boolean = when (Character.UnicodeScript.of(cp)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
        Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> true
        else -> false
    }

    /** Normalized Latin word (NFD, combining marks dropped, lowercased); empty when nothing usable remains. */
    private fun normWord(raw: String): String {
        val n = Normalizer.normalize(raw, Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .lowercase(Locale.ROOT)
        return n.filter { Character.isLetterOrDigit(it.code) }
    }

    private sealed interface Run {
        data class Cjk(val chars: List<String>) : Run
        data class Word(val value: String) : Run
    }

    private fun runs(text: String, onWord: (String) -> Unit): List<Run> {
        val out = mutableListOf<Run>()
        val cjk = mutableListOf<String>()
        val word = StringBuilder()
        fun flushCjk() { if (cjk.isNotEmpty()) { out += Run.Cjk(cjk.toList()); cjk.clear() } }
        fun flushWord() {
            if (word.isNotEmpty()) {
                val w = normWord(word.toString()); word.setLength(0)
                if (w.isNotEmpty()) { out += Run.Word(w); onWord(w) }
            }
        }
        text.codePoints().forEach { cp ->
            when {
                isCjk(cp) -> { flushWord(); cjk += String(Character.toChars(cp)) }
                Character.isLetterOrDigit(cp) || Character.getType(cp) == Character.NON_SPACING_MARK.toInt() -> {
                    flushCjk(); word.appendCodePoint(cp)
                }
                else -> { flushWord(); flushCjk() }
            }
        }
        flushWord(); flushCjk()
        return out
    }

    /** Indexed terms: CJK unigrams + bigrams, Latin normalized words. Order is irrelevant (queries AND terms). */
    fun tokensOf(text: String): List<String> {
        val out = LinkedHashSet<String>()
        for (run in runs(text) {}) when (run) {
            is Run.Cjk -> {
                run.chars.forEach { out += "u$it" }
                for (i in 0 until run.chars.size - 1) out += "b${run.chars[i]}${run.chars[i + 1]}"
            }
            is Run.Word -> out += "w${run.value}"
        }
        return out.toList()
    }

    /** FTS4 MATCH expression for [raw]; null when no usable term exists. Tokens are generator-controlled and safe bare. */
    fun matchExpression(raw: String): String? {
        val q = raw.trim().take(200)
        if (q.isEmpty()) return null
        val parts = mutableListOf<Pair<String, Boolean>>()
        val seen = HashMap<String, Int>()
        fun add(t: String, prefix: Boolean) {
            val i = seen[t]
            if (i == null) { seen[t] = parts.size; parts += t to prefix } else if (prefix) parts[i] = t to true
        }
        val list = runs(q) {}
        list.forEachIndexed { i, run ->
            val isLast = i == list.lastIndex
            when (run) {
                is Run.Cjk -> if (run.chars.size == 1) add("u${run.chars[0]}", false)
                else for (j in 0 until run.chars.size - 1) add("b${run.chars[j]}${run.chars[j + 1]}", false)
                is Run.Word -> add("w${run.value}", isLast && !q.last().isWhitespace())
            }
        }
        if (parts.isEmpty()) return null
        return parts.joinToString(" AND ") { (t, prefix) -> if (prefix) "$t*" else t }
    }

    /** A searchable index row for one event, or null when the event is not shown as a searchable message. */
    fun entry(sessionId: String, seq: Long, type: String, data: JsonObject): Entry? {
        // Replacement markers (rewinds, prunes, compaction replacements) are never new content.
        if (data[SURFACE_OP_KEY] != null) return null
        val text = when (type) {
            "user/message" -> {
                if (data.obj("source")?.str("kind") != "user") return null
                contentText(data["content"]).also { if (it.startsWith(APP_PROMPT_PREFIX)) return null }
            }
            "assistant/message" -> contentText(data.obj("message")?.get("content"))
            else -> return null
        }.trim()
        if (text.isEmpty()) return null
        val tokens = tokensOf(text)
        if (tokens.isEmpty()) return null
        return Entry(sessionId, seq, tokens.joinToString(" "), text)
    }

    /**
     * The engine seq range an empty `replace` marker took back (Surface.removed) — only message types
     * with an empty content array can remove things; a non-empty replace is a compaction/prune and hides nothing.
     */
    fun removalRange(type: String, data: JsonObject): LongRange? {
        if (type != "user/message" && type != "assistant/message") return null
        val op = data[SURFACE_OP_KEY] as? JsonObject ?: return null
        if (op.str("op") != "replace") return null
        val start = (op["startSeq"] as? JsonPrimitive)?.longOrNull ?: return null
        val end = (op["endSeq"] as? JsonPrimitive)?.longOrNull ?: return null
        if (end < start) return null
        val content = if (type == "user/message") data["content"] else data.obj("message")?.get("content")
        val empty = (content as? JsonArray)?.isEmpty() ?: (content == null)
        if (!empty) return null
        return start..end
    }

    /** Index rows for a session's events, excluding events removed by a later empty replace. */
    fun entriesFor(sessionId: String, events: List<IndexedEvent>): List<Entry> {
        val removed = events.mapNotNull { removalRange(it.type, it.data) }
        val bySeq = LinkedHashMap<Long, Entry>()
        for (e in events) {
            if (removed.any { e.seq in it }) continue
            entry(sessionId, e.seq, e.type, e.data)?.let { bySeq[it.seq] = it }
        }
        return bySeq.values.sortedBy { it.seq }
    }

    /** A short excerpt around the earliest query term, with ellipses on the cut sides. */
    fun snippet(text: String, raw: String, maxChars: Int = 120): String {
        val clean = text.replace(Regex("\\s+"), " ").trim()
        if (clean.length <= maxChars) return clean
        val q = raw.trim()
        val needles = (listOf(q) + q.split(Regex("\\s+"))).filter { it.isNotEmpty() }.distinct()
        var at = -1
        for (n in needles) {
            val p = clean.indexOf(n, ignoreCase = true)
            if (p >= 0 && (at < 0 || p < at)) at = p
        }
        val latestStart = (clean.length - maxChars).coerceAtLeast(0)
        val start = if (at < 0) 0 else (at - maxChars / 4).coerceIn(0, latestStart)
        val end = (start + maxChars).coerceAtMost(clean.length)
        val body = clean.substring(start, end).trim()
        return (if (start > 0) "…" else "") + body + (if (end < clean.length) "…" else "")
    }

    /**
     * Fills the FTS table from an existing v7 `events` log during the 7 → 8 migration. Runs in
     * Kotlin because Android's SQLite lacks JSON1 to parse message blocks in SQL.
     */
    fun backfill(db: SupportSQLiteDatabase) {
        val insert = db.compileStatement("INSERT INTO message_fts (sessionId, seq, tokens, text) VALUES (?, ?, ?, ?)")
        try {
            db.query("SELECT sessionId, seq, type, json FROM events WHERE type IN ('user/message', 'assistant/message') ORDER BY sessionId, seq").use { c ->
                var sid: String? = null
                val rows = mutableListOf<IndexedEvent>()
                fun flush() {
                    val id = sid ?: return
                    for (e in entriesFor(id, rows)) {
                        insert.clearBindings()
                        insert.bindString(1, e.sessionId); insert.bindLong(2, e.seq)
                        insert.bindString(3, e.tokens); insert.bindString(4, e.text)
                        insert.executeInsert()
                    }
                    rows.clear()
                }
                while (c.moveToNext()) {
                    val current = c.getString(0)
                    if (current != sid) { flush(); sid = current }
                    val data = runCatching { RpcJson.parseToJsonElement(c.getString(3)) as? JsonObject }.getOrNull() ?: continue
                    rows += IndexedEvent(c.getLong(1), c.getString(2), data)
                }
                flush()
            }
        } finally {
            insert.close()
        }
    }
}
