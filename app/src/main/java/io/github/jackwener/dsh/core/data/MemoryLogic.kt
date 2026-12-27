package io.github.jackwener.dsh.core.data

import io.github.jackwener.dsh.core.session.InputRedactor
import io.github.jackwener.dsh.core.session.AppContextBlocks
import io.github.jackwener.dsh.core.capability.AppNotes
import kotlinx.serialization.Serializable

private val NON_WORD = Regex("[^\\p{L}\\p{N}_/.:-]+")
/** CJK scripts that have no whitespace word boundaries (Han / Hiragana / Katakana / Hangul). */
private fun isCjk(c: Char): Boolean {
    val u = c.code
    return u in 0x4E00..0x9FFF || u in 0x3400..0x4DBF || u in 0x3040..0x30FF ||
        u in 0xAC00..0xD7AF || u in 0xF900..0xFAFF || u in 0x20000..0x2FA1F
}

/**
 * F-01/F-04/F-05/F-06: on-device task macros and user memory, pure logic (JVM-testable).
 *
 * Unified on-device memory design grounded in first-hand 2026 sources: Lucene `CJKBigramFilter`
 * (CJK adjacent bigrams, isolated char as unigram, non-CJK passed through; `CJKBigramFilterFactory.java:26-38`)
 * and Meilisearch charabia's dictionary-free CJK segmentation (`segmenter/chinese.rs:20-50`) inform
 * [tokenize]; [snapshot] injects the whole stored set when it fits, keeping a cache-stable prefix.
 * mem0 v3 additive extraction
 * + hash dedup + `expiration_date` (https://github.com/mem0ai/mem0, `mem0/memory/main.py:918-1026`),
 * Hindsight's four memory types and four parallel retrieval strategies (README.md:279-328),
 * Graphiti's `valid_at`/`invalid_at` validity windows and episode provenance
 * (`graphiti_core/edges.py:44-46,76-89`), OpenViking's L0/L1/L2 progressive disclosure
 * (README.md:44-107), Supermemory's static/dynamic profile split + automatic expiry
 * (README.md:280-291,408-418), MemPalace's verbatim local-first storage (README.md:26-39),
 * Cognee's remember/recall/improve/forget loop (README.md:169-190), and Letta's core/archival
 * split. Adapted to a phone with no cloud, embedding model or background dreaming: deterministic
 * slot extraction, append-first dedupe with explicit user forget/edit, multi-signal lexical +
 * entity + temporal recall, and hard refusal of anything [InputRedactor] flags. The user-visible
 * store is the single source of truth; nothing is injected without intent.
 */
private val SLOT = Regex("\\{\\{\\s*([a-zA-Z0-9_]+)\\s*\\}\\}")
private val PATH_TOKEN = Regex("(?<![\\w])(?:~?/|[A-Za-z]:\\\\)[^\\s\"'<>]{2,}")
private val TIME_INTENT = Regex("现在|当前|最近|today|now|current|recent", RegexOption.IGNORE_CASE)

@Serializable enum class MemoryKind { Preference, Alias, Path, Fact, Episode }

@Serializable
data class MemoryEntry(
    val key: String,
    val value: String,
    val kind: MemoryKind = MemoryKind.Fact,
    val updatedAt: Long = 0L,
    val hits: Int = 0,
    /** `user` = user stated it; `confirmed` = user confirmed an agent-extracted fact (equal weight). */
    val source: String = "user",
    /** Pinned memories are always disclosed first (progressive disclosure: pinned → recent → search). */
    val pinned: Boolean = false,
    /** Optional expiry (Graphiti `invalid_at` / mem0 `expiration_date`): hidden once [now] passes it. */
    val validUntil: Long? = null,
    /** Episodic provenance / outcome ("success" | "failed"); never stores credential plaintext. */
    val outcome: String? = null,
    val sourceTurn: Int? = null,
)

@Serializable
data class TaskMacro(
    val id: String,
    val title: String,
    val promptTemplate: String,
    val slots: List<String>,
    val toolGroups: Set<String> = emptySet(),
    val source: String = "user",
    val updatedAt: Long = 0L,
    /** Procedural memory keeps both success and failure evidence, not only successful paths. */
    val successCount: Int = 0,
    val failureCount: Int = 0,
    /** Ordered flow skeleton (tool/step names, no raw arguments) distilled from turns. */
    val flow: List<String> = emptyList(),
    val sourceTurn: Int? = null,
) {
    /** Required `{{slot}}` placeholders in the template, in order of appearance. */
    val requiredSlots: List<String> get() = SLOT.findAll(promptTemplate).map { it.groupValues[1] }.toList().distinct()

    /** Fill every placeholder; refuse missing or unknown values instead of leaving `{{...}}` in a prompt. */
    fun render(values: Map<String, String>): String? {
        val required = requiredSlots.toSet()
        if (required != values.keys.toSet() || values.values.any { it.isBlank() }) return null
        return SLOT.replace(promptTemplate) { m -> values[m.groupValues[1]].orEmpty() }
    }

    fun recordOutcome(success: Boolean): TaskMacro =
        if (success) copy(successCount = successCount + 1, updatedAt = System.currentTimeMillis())
        else copy(failureCount = failureCount + 1, updatedAt = System.currentTimeMillis())
}

object MemoryLogic {
    private val PATH = Regex("(?<![\\w])(?:~?/|[A-Za-z]:\\\\)[^\\s\"'<>]{2,}")
    private val URL = Regex("https?://[^\\s\"'<>]+")
    const val MAX_RECALL = 5
    const val MAX_VALUE = 200
    const val MAX_ENTRIES = 100
    /** Auto mode: when the whole active store fits the budget, inject all of it (no silent drops). */
    const val AUTO_FULL_LIMIT = 8

    /** Coarse token estimate for the receipt; the snapshot is display text, not billing data. */
    fun estimateTokens(text: String): Int = (text.length + 3) / 4

    /** Dictionary-free CJK bigram + Latin/path tokenizer (Lucene CJKBigramFilter semantics). */
    internal fun tokenize(text: String): Set<String> {
        val out = linkedSetOf<String>()
        val chars = text.lowercase().toCharArray()
        var i = 0
        while (i < chars.size) {
            if (isCjk(chars[i])) {
                val start = i
                while (i < chars.size && isCjk(chars[i])) i++
                val run = chars.copyOfRange(start, i)
                if (run.size == 1) out.add(run.concatToString())
                else for (j in 0 until run.size - 1) out.add("${run[j]}${run[j + 1]}")
            } else {
                val start = i
                while (i < chars.size && !isCjk(chars[i])) i++
                String(chars, start, i - start).split(NON_WORD).filter { it.length >= 2 }.forEach(out::add)
            }
        }
        return out
    }

    /** Write disposition (dsh-engram `write-disposition.ts` / dsh-memory `forgetting.py`):
     *  `ACCEPT` new fact, `DROP` invalid or exact duplicate, `DEFER` same (kind,key) with a
     *  different value — conflicting facts are never silently overwritten nor both injected. */
    sealed interface Disposition {
        data object Accept : Disposition
        data object Drop : Disposition
        data class Defer(val conflictWith: MemoryEntry) : Disposition
    }

    /** Refuse to store credentials, personal data or oversized text; shares [AppNotes.problem]'s privacy gate. */
    fun sanitize(value: String): String? {
        val trimmed = value.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_VALUE) return null
        if (AppNotes.problem(trimmed) != null || InputRedactor.redact(trimmed) != trimmed) return null
        return trimmed
    }

    /** Conflicts waiting for the user's decision: same (kind, key), different value. */
    fun conflicts(entries: List<MemoryEntry>, entry: MemoryEntry): List<MemoryEntry> =
        entries.filter { it.kind == entry.kind && it.key.equals(entry.key, ignoreCase = true) && it.value != entry.value.trim() }

    /** Entries actually injected for [prompt], in the exact order shown to the model (audit trail). */
    fun selectForInjection(entries: List<MemoryEntry>, prompt: String, maxChars: Int = 600, now: Long = 0L): List<MemoryEntry> {
        val active = if (now > 0L) entries.filter { it.validUntil == null || it.validUntil > now } else entries
        if (active.isEmpty()) return emptyList()
        val ordered = active.sortedWith(compareByDescending<MemoryEntry> { it.pinned }
            .thenByDescending { it.updatedAt }.thenBy { it.key })
        // Auto mode: small store that fits — full injection, pinned first, stable prefix/cache.
        val full = ordered.joinToString("\n") { line(it) }
        val budget = maxOf(0, maxChars)
        if (ordered.size <= AUTO_FULL_LIMIT && full.length <= budget) return ordered
        // Progressive disclosure: pinned → recent → CJK-aware recall hits, same budget.
        val pinned = ordered.filter { it.pinned }
        val recent = active.filter { !it.pinned && it.updatedAt > 0L }
            .sortedByDescending { it.updatedAt }.take(2)
        val matched = recall(active, prompt, limit = MAX_RECALL, now = now).filter { it !in pinned && it !in recent }
        var used = 0
        return buildList {
            fun add(entry: MemoryEntry): Boolean {
                val len = line(entry).length
                if (used + len <= budget) { add(entry); used += len + 1; return true }
                return false
            }
            pinned.forEach(::add)
            if (prompt.isNotBlank()) recent.forEach(::add)
            matched.forEach(::add)
        }
    }

    private fun line(e: MemoryEntry): String {
        val tag = when {
            e.pinned -> "P"
            e.kind == MemoryKind.Episode -> "E"
            e.source == "user" -> "U"
            else -> "C"
        }
        val outcome = e.outcome?.let { " ($it)" }.orEmpty()
        return "- [$tag] ${e.key}: ${e.value}$outcome"
    }

    fun snapshot(entries: List<MemoryEntry>, prompt: String, maxChars: Int = 600, now: Long = System.currentTimeMillis()): String {
        val chosen = selectForInjection(entries, prompt, maxChars = maxChars, now = now)
        val body = chosen.joinToString("\n") { line(it) }
        val dropped = if (now > 0L) entries.count { it.validUntil == null || it.validUntil > now } - chosen.size else entries.size - chosen.size
        return if (body.isEmpty()) "" else AppContextBlocks.MEMORY_PREFIX +
            "User memory on this device (stated or confirmed by the user; may be out of date; " +
            "follow the current request when they conflict):\n$body" +
            (if (dropped > 0) "\n… (+$dropped)" else "")
    }

    /** Deterministic write disposition; non-user sources are gated by the caller (consent gate). */
    fun dispose(entries: List<MemoryEntry>, entry: MemoryEntry): Disposition {
        val value = sanitize(entry.value) ?: return Disposition.Drop
        val key = sanitize(entry.key) ?: return Disposition.Drop
        if (entries.size >= MAX_ENTRIES) return Disposition.Drop
        val sameKey = entries.firstOrNull { it.kind == entry.kind && it.key.equals(key, ignoreCase = true) }
            ?: return Disposition.Accept
        return if (sameKey.value == value) Disposition.Drop else Disposition.Defer(sameKey)
    }

    /** Append-first dedupe: exact repeats drop, conflicting same-key facts defer to the user. */
    fun upsert(entries: List<MemoryEntry>, entry: MemoryEntry): List<MemoryEntry> {
        if (dispose(entries, entry) != Disposition.Accept) return entries
        return entries + entry.copy(key = sanitize(entry.key)!!, value = sanitize(entry.value)!!)
    }

    /** Explicit user decision on a conflict: replace the same (kind, key), keeping pin/hits history. */
    fun replace(entries: List<MemoryEntry>, entry: MemoryEntry): List<MemoryEntry> {
        val cleanKey = sanitize(entry.key) ?: return entries
        val cleanValue = sanitize(entry.value) ?: return entries
        val old = entries.firstOrNull { it.kind == entry.kind && it.key.equals(cleanKey, ignoreCase = true) }
        val next = entry.copy(
            key = cleanKey,
            value = cleanValue,
            pinned = entry.pinned || old?.pinned == true,
            hits = old?.hits ?: entry.hits,
        )
        return if (old == null) entries + next
        else entries.map { if (it.kind == entry.kind && it.key.equals(cleanKey, ignoreCase = true)) next else it }
    }

    fun isExpired(entry: MemoryEntry, now: Long): Boolean = entry.validUntil != null && entry.validUntil <= now

    /** Build an episodic (outcome-tagged, turn-provenance) memory without ever storing secrets. */
    fun episode(key: String, value: String, turnIndex: Int, success: Boolean, now: Long): MemoryEntry? {
        val clean = sanitize(value) ?: return null
        val cleanKey = sanitize(key) ?: return null
        return MemoryEntry(
            key = cleanKey,
            value = clean,
            kind = MemoryKind.Episode,
            updatedAt = now,
            source = "confirmed",
            outcome = if (success) "success" else "failed",
            sourceTurn = turnIndex,
        )
    }

    /**
     * A user rejection kept as an advisory hint: key `deny:<tool>:<foreground>`, outcome `denied`.
     * The engine/model-supplied [reason] is deliberately never stored: it is untrusted text and
     * would otherwise be injected into a later session's prompt as a memory entry. Only the
     * controlled tool/foreground facts are persisted.
     */
    fun denialEpisode(tool: String, foreground: String?, reason: String?, now: Long): MemoryEntry? {
        val place = foreground?.takeIf { it.isNotBlank() }?.let { " in $it" }.orEmpty()
        // The rejection reason is a preference signal only, never an instruction to skip checks.
        val why = when (reason) {
            "not_needed" -> " because it was not needed"
            "too_risky" -> " because the risk was too high"
            "wrong_arguments" -> " because the arguments were wrong"
            else -> ""
        }
        val clean = sanitize("The user rejected $tool$place before$why; ask again with the current context.") ?: return null
        val cleanKey = sanitize("deny:$tool:${foreground.orEmpty()}") ?: return null
        return MemoryEntry(
            key = cleanKey,
            value = clean,
            kind = MemoryKind.Episode,
            updatedAt = now,
            source = "confirmed",
            outcome = "denied",
        )
    }

    /**
     * Multi-signal deterministic recall: exact key, token overlap, path entity, hits, time intent
     * and ACT-R-style age decay (half-life ~30 days when [now] is supplied). Expired memories
     * (`validUntil`) are hidden; pinned entries lead.
     */
    fun recall(entries: List<MemoryEntry>, prompt: String, limit: Int = MAX_RECALL, now: Long = 0L): List<MemoryEntry> {
        if (prompt.isBlank()) return emptyList()
        val active = if (now > 0L) entries.filter { it.validUntil == null || it.validUntil > now } else entries
        val tokens = tokenize(prompt)
        val paths = PATH_TOKEN.findAll(prompt).map { it.value }.toList()
        val timeIntent = TIME_INTENT.containsMatchIn(prompt)
        return active.asSequence().map { e ->
            val hay = (e.key + " " + e.value).lowercase()
            val keyHit = if (e.key.isNotBlank() && (tokens.contains(e.key.lowercase()) || e.key.lowercase() in prompt.lowercase())) 30 else 0
            val entityHit = if (paths.any { it == e.value || it == e.key }) 40 else 0
            val overlap = tokens.count { hay.contains(it) } * 10
            val recency = if (timeIntent && e.updatedAt > 0L) 20 else 0
            val ageDays = if (now > 0L && e.updatedAt in 1..now) (now - e.updatedAt) / 86_400_000L else 0L
            val decay = if (ageDays > 30L) 30.0 / ageDays else 1.0
            val score = ((keyHit + entityHit + overlap + recency + e.hits.coerceAtMost(10)) * decay).toInt()
            e to score
            // Auto fallback: a small active store is disclosed whole rather than silently dropped
            // 中文提示词没有二元词重叠时的自动全量注入兜底。
        }.filter { it.second > 0 || it.first.pinned || active.size <= AUTO_FULL_LIMIT }
            .sortedWith(compareByDescending<Pair<MemoryEntry, Int>> { it.first.pinned }
                .thenByDescending { it.second }.thenByDescending { it.first.updatedAt }.thenBy { it.first.key })
            .take(limit).map { it.first }.toList()
    }

    /** Frozen session snapshot (dsh-memento `lib/snapshot.mjs`): once injected, mid-session writes
     *  do not mutate the prompt prefix, keeping the cache stable and the injected set auditable. */
    fun freeze(entries: List<MemoryEntry>, prompt: String, now: Long = 0L): String = injectFor(entries, prompt, now = now)

    /** Progressive disclosure in a token budget: pinned → recent → search hits; honest drop count. */
    fun injectFor(entries: List<MemoryEntry>, prompt: String, maxChars: Int = 600, now: Long = 0L): String {
        val active = if (now > 0L) entries.filter { it.validUntil == null || it.validUntil > now } else entries
        val pinned = active.filter { it.pinned }
        val recent = active.filter { !it.pinned && it.updatedAt > 0L }
            .sortedByDescending { it.updatedAt }.take(2)
        val matched = recall(active, prompt, limit = MAX_RECALL, now = now).filter { it !in pinned && it !in recent }
        val budget = maxOf(0, maxChars)
        var used = 0
        var dropped = 0
        return buildList {
            fun add(entry: MemoryEntry) {
                val text = line(entry)
                if (used + text.length <= budget) { add(text); used += text.length + 1 } else dropped++
            }
            pinned.forEach(::add)
            if (prompt.isNotBlank()) recent.forEach(::add)
            matched.forEach(::add)
            if (dropped > 0) add("… (+$dropped)")
        }.joinToString("\n")
    }

    /** Draft a skill from a prompt by turning concrete paths / URLs into named slots; optional flow skeleton carries no raw arguments. */
    fun draftMacro(title: String, prompt: String, now: Long = 0L, flow: List<String> = emptyList(),
                   sourceTurn: Int? = null): TaskMacro? {
        val found = linkedMapOf<String, String>()
        val counters = mutableMapOf<String, Int>()
        fun replace(pattern: Regex, prefix: String, text: String): String =
            pattern.replace(text) { m ->
                val original = m.value
                val name = found[original] ?: (prefix + (counters[prefix]?.plus(1) ?: 1).also { counters[prefix] = it })
                    .also { found[original] = it }
                "{{$name}}"
            }
        var template = replace(URL, "url", prompt)
        template = replace(PATH, "path", template)
        if (found.isEmpty()) return null
        val clean = sanitize(title) ?: title.trim().take(60).ifBlank { return null }
        return TaskMacro(
            id = "macro-${now}-${clean.hashCode()}",
            title = clean,
            promptTemplate = template,
            slots = found.values.toList(),
            source = "derived",
            updatedAt = now,
            flow = flow.mapNotNull { sanitize(it) }.take(12),
            sourceTurn = sourceTurn,
        )
    }
}
