package io.github.jackwener.dsh.core.proactive

import io.github.jackwener.dsh.core.capability.ScreenPrivacy
import io.github.jackwener.dsh.core.capability.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.util.concurrent.atomic.AtomicBoolean

/**
 * B07 只读主动引导 (guide + companion), pure and JVM-testable. Everything here decides whether a
 * suggestion may happen at all: package/page filters, the privacy-processed payload, the local
 * salience gate, the frequency budget and the local counters. No Android imports, no execution
 * surface — the coordinator (service layer) does the observing, calling and drawing.
 */
object ProactivePolicy {
    /** Bounds mirrored by js/packages/plugin-guard/proactive.js (the engine clamps again). */
    const val MAX_ELEMENTS = 60
    const val MAX_FIELD_CHARS = 120
    const val MAX_TEXT_CHARS = 4000
    const val SAY_MAX = 160
    const val WHY_MAX = 200

    /** Companion pacing (§4): one minute between chips, 4/hour, 12/day, 30 min after an ignore. */
    const val MIN_GAP_MS = 60_000L
    const val HOUR_MS = 3_600_000L
    const val HOUR_LIMIT = 4
    const val DAY_MS = 24L * HOUR_MS
    const val DAY_LIMIT = 12
    const val IGNORE_COOLDOWN_MS = 30L * 60_000
    /** Two consecutive ignores silence suggestions for the rest of the day (24 h rolling). */
    const val IGNORE_STREAK = 2
    const val SILENCE_MS = DAY_MS
    /** An unanswered chip counts as ignored after this long. */
    const val CHIP_TIMEOUT_MS = 15_000L
    /** Screen content must be still for this long before companion salience is evaluated. */
    const val STABLE_MS = 1_500L
    /** The guide highlight survives this long, or until the package/window changes. */
    const val HIGHLIGHT_MS = 8_000L
    /** Local counters only; anything larger is pruned, nothing textual is ever stored. */
    const val MAX_KEYS = 80

    const val MODE_GUIDE = "guide"
    const val MODE_COMPANION = "companion"

    /** System surfaces that must never see a suggestion (DSH itself and IMEs are filtered separately). */
    val EXCLUDED_PACKAGES = setOf(
        "com.android.systemui",
        "com.android.permissioncontroller",
        "com.google.android.permissioncontroller",
    )

    /** The package is DSH's own, a system permission/security surface, or unknown. */
    fun excluded(pkg: String?, self: String): Boolean =
        pkg == null || pkg == self || pkg.startsWith("$self.") || pkg in EXCLUDED_PACKAGES

    /** A page with a password field is skipped entirely; its content never reaches the model. */
    fun hasPasswordField(elements: List<UiElement>): Boolean = elements.any { it.password }

    /** One model-facing element: app window only, redacted text, position dropped. */
    data class Element(val id: Int, val cls: String, val text: String?, val desc: String?, val flags: List<String>, val editable: Boolean)

    /**
     * The payload the model may see: app-window elements (`system=false`), text/desc through
     * [ScreenPrivacy.redact], at most [MAX_ELEMENTS] elements and [MAX_TEXT_CHARS] text characters.
     * Password fields are dropped here too — the read site blanks them and the page-level check
     * skips such pages first, so the flag should never even arrive. Ids are the indexes of this
     * filtered list — the only ids a suggestion may point at.
     */
    fun payload(elements: List<UiElement>, regexes: List<Regex>): List<Element> {
        val out = ArrayList<Element>()
        var used = 0
        for (e in elements) {
            if (e.system || e.password) continue
            if (out.size >= MAX_ELEMENTS) break
            val text = ScreenPrivacy.redact(e.text, regexes)?.take(MAX_FIELD_CHARS)
            val desc = ScreenPrivacy.redact(e.desc, regexes)?.take(MAX_FIELD_CHARS)
            val budget = (text?.length ?: 0) + (desc?.length ?: 0) + 24
            if (used + budget > MAX_TEXT_CHARS) break
            used += budget
            out += Element(out.size, e.cls, text?.takeIf { it.isNotBlank() }, desc?.takeIf { it.isNotBlank() }, e.flags, e.editable)
        }
        return out
    }

    /** `proactiveNever` entries are `companion|<package>` (guide is never silenced, §6). */
    fun neverKey(pkg: String): String = "$MODE_COMPANION|$pkg"
    fun silenced(pkg: String?, never: Set<String>): Boolean = pkg != null && neverKey(pkg) in never

    /** The model's answer: a sentence, an optional node id from this snapshot's ids, nothing else. */
    data class Suggestion(val say: String, val target: Int?, val why: String?, val confidence: Double?)

    /**
    * Validates the engine's `{suggestion:{say,targetNodeId?,why?,confidence?}}` — or `{suggestion:null}`.
    * Null (a decline or any deviation: extra fields, unknown node id, too-short say) means
    * "nothing to show"; the coordinator stays silent, exactly as on a model failure.
    */
    private val TOP_KEYS = setOf("suggestion")
    private val SUGGESTION_KEYS = setOf("say", "targetNodeId", "why", "confidence")

    fun parse(res: JsonObject?, ids: IntRange): Suggestion? {
        if (res != null && res.keys.any { it !in TOP_KEYS }) return null
        val s = res?.get("suggestion") as? JsonObject ?: return null
        if (s.keys.any { it !in SUGGESTION_KEYS }) return null
        val say = prim(s, "say")?.contentOrNull?.trim()?.take(SAY_MAX) ?: return null
        if (say.length < 2) return null
        val target = prim(s, "targetNodeId")?.intOrNull?.takeIf { it in ids }
        val why = prim(s, "why")?.contentOrNull?.trim()?.take(WHY_MAX)?.takeIf { it.isNotEmpty() }
        val confidence = prim(s, "confidence")?.doubleOrNull?.takeIf { it in 0.0..1.0 }
        return Suggestion(say, target, why, confidence)
    }

    private fun prim(o: JsonObject, key: String): JsonPrimitive? = (o[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }

    /** The request's `elements` array, exactly what the engine contract expects. */
    fun elementsJson(elements: List<Element>): JsonArray = buildJsonArray {
        elements.forEach { e ->
            add(buildJsonObject {
                put("id", e.id)
                put("cls", e.cls)
                e.text?.let { put("text", it) }
                e.desc?.let { put("desc", it) }
                put("flags", JsonArray(e.flags.map { JsonPrimitive(it) }))
                put("editable", e.editable)
            })
        }
    }

    /**
     * App-window element indexes of a snapshot: the payload's ids point into this list, so it must
     * filter exactly like [payload] does (no system, no password elements) or an accepted
     * `targetNodeId` would resolve to the wrong node.
     */
    fun originalIndexes(elements: List<UiElement>): List<Int> =
        elements.withIndex().filter { !it.value.system && !it.value.password }.map { it.index }

    /**
     * Single-flight gate for the companion RPC: at most one model call at a time. While held,
     * new salience pulses neither start a second call nor burn the budget.
     */
    class SingleFlight {
        private val busy = AtomicBoolean(false)

        /** Acquires the slot; `false` means a request is already in flight. */
        fun tryEnter(): Boolean = busy.compareAndSet(false, true)

        /** True while a request is in flight (the salience `pending` flag reads this). */
        fun inFlight(): Boolean = busy.get()

        /** Releases the slot; safe to call from a `finally` (idempotent). */
        fun exit() { busy.set(false) }
    }

    /**
     * Rolling-window frequency budget (§4): `shownThisHour` counts against a window anchor that
     * resets once [HOUR_MS] passed, likewise the day. All transitions are pure.
     */
    data class Budget(
        val lastShownAt: Long = 0,
        val shownThisHour: Int = 0,
        val hourAnchor: Long = 0,
        val shownToday: Int = 0,
        val dayAnchor: Long = 0,
        val ignoreStreak: Int = 0,
        val cooldownUntil: Long = 0,
        val silentUntil: Long = 0,
    ) {
        companion object { val NONE = Budget() }
    }

    fun hourShown(b: Budget, now: Long): Int = if (now - b.hourAnchor < HOUR_MS) b.shownThisHour else 0
    fun dayShown(b: Budget, now: Long): Int = if (now - b.dayAnchor < DAY_MS) b.shownToday else 0

    fun canSuggest(b: Budget, now: Long): Boolean =
        now >= b.cooldownUntil && now >= b.silentUntil && now - b.lastShownAt >= MIN_GAP_MS &&
            hourShown(b, now) < HOUR_LIMIT && dayShown(b, now) < DAY_LIMIT

    fun onShown(b: Budget, now: Long): Budget {
        val h = hourShown(b, now)
        val d = dayShown(b, now)
        return b.copy(lastShownAt = now, hourAnchor = if (h == 0) now else b.hourAnchor, shownThisHour = h + 1,
            dayAnchor = if (d == 0) now else b.dayAnchor, shownToday = d + 1)
    }

    /** Adopting resets the ignore streak (and an active ignore cooldown). */
    fun onAdopted(b: Budget): Budget = b.copy(ignoreStreak = 0, cooldownUntil = 0)

    fun onIgnored(b: Budget, now: Long): Budget {
        val streak = b.ignoreStreak + 1
        return b.copy(ignoreStreak = streak, cooldownUntil = now + IGNORE_COOLDOWN_MS,
            silentUntil = if (streak >= IGNORE_STREAK) now + SILENCE_MS else b.silentUntil)
    }

    /**
     * Everything that must hold before companion looks at the screen (§4 local salience). Guide is
     * user-initiated: the coordinator applies only the safety filters and skips this gate.
     */
    data class Salience(
        val companionOn: Boolean,
        val ballOn: Boolean,
        val screenOn: Boolean,
        val locked: Boolean,
        val pkg: String?,
        val self: String,
        val imeShown: Boolean,
        val focusedEditable: Boolean,
        val password: Boolean,
        val blocked: Boolean,
        val pending: Boolean,
        val never: Set<String>,
        val budget: Budget,
        val stableMs: Long,
        val now: Long,
    )

    fun salient(s: Salience): Boolean =
        s.companionOn && s.ballOn && s.screenOn && !s.locked && !s.imeShown && !s.focusedEditable &&
            !s.password && !s.blocked && !s.pending && !excluded(s.pkg, s.self) &&
            !silenced(s.pkg, s.never) && s.stableMs >= STABLE_MS && canSuggest(s.budget, s.now)

    /** Local counters, keyed `mode|package|event` (§6). Never screen text, never token counts. */
    data class Stats(val counts: Map<String, Int> = emptyMap(), val budget: Budget = Budget.NONE)

    fun statKey(mode: String, pkg: String, event: String): String = "$mode|$pkg|$event"
    const val SHOWN = "shown"
    const val ADOPTED = "adopted"
    const val IGNORED = "ignored"
    const val NEVER = "never"

    fun bump(s: Stats, mode: String, pkg: String, event: String): Stats {
        val key = statKey(mode, pkg, event)
        val counts = s.counts.toMutableMap()
        counts[key] = (counts[key] ?: 0) + 1
        // Keep the map bounded: drop the least-counted entries once the cap is passed.
        while (counts.size > MAX_KEYS) {
            val victim = counts.minByOrNull { (k, v) -> v * 1000 + k.length }?.key ?: break
            counts.remove(victim)
        }
        return Stats(counts, s.budget)
    }

    fun encode(s: Stats): String = buildJsonObject {
        put("counts", buildJsonObject { s.counts.forEach { (k, v) -> put(k, v) } })
        put("budget", buildJsonObject {
            val b = s.budget
            put("ls", b.lastShownAt); put("sh", b.shownThisHour); put("ha", b.hourAnchor)
            put("st", b.shownToday); put("da", b.dayAnchor); put("is", b.ignoreStreak)
            put("cu", b.cooldownUntil); put("su", b.silentUntil)
        })
    }.toString()

    private val json = Json { ignoreUnknownKeys }
    private val budgetFields = listOf("ls", "sh", "ha", "st", "da", "is", "cu", "su")

    fun decode(raw: String?): Stats {
        if (raw.isNullOrBlank()) return Stats()
        val o = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull() ?: return Stats()
        val counts = (o["counts"] as? JsonObject)?.mapNotNull { (k, v) ->
            (v as? JsonPrimitive)?.takeIf { it !is JsonNull }?.intOrNull?.takeIf { it > 0 }?.let { k to it }
        }?.toMap() ?: emptyMap()
        val b = (o["budget"] as? JsonObject)?.let { bo ->
            val f = budgetFields.map { k -> (bo[k] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.longOrNullSafe() ?: 0L }
            Budget(f[0], f[1].toInt(), f[2], f[3].toInt(), f[4], f[5].toInt(), f[6], f[7])
        } ?: Budget.NONE
        return Stats(counts, b)
    }

    private fun JsonPrimitive.longOrNullSafe(): Long? = contentOrNull?.toLongOrNull()

    /** 采纳率: adopted / shown for the mode, percent rounded; null before the first shown chip. */
    fun adoptionRate(s: Stats, mode: String = MODE_COMPANION): Int? {
        val shown = s.counts.filterKeys { it.startsWith("$mode|") && it.endsWith("|$SHOWN") }.values.sum()
        if (shown == 0) return null
        val adopted = s.counts.filterKeys { it.startsWith("$mode|") && it.endsWith("|$ADOPTED") }.values.sum()
        return (adopted * 100.0 / shown).toInt()
    }

    /** 打扰率: (ignored + never) / shown for the mode, percent rounded; null before the first shown chip. */
    fun disturbRate(s: Stats, mode: String = MODE_COMPANION): Int? {
        val shown = s.counts.filterKeys { it.startsWith("$mode|") && it.endsWith("|$SHOWN") }.values.sum()
        if (shown == 0) return null
        val dismissed = s.counts.filterKeys { it.startsWith("$mode|") && (it.endsWith("|$IGNORED") || it.endsWith("|$NEVER")) }.values.sum()
        return (dismissed * 100.0 / shown).toInt()
    }
}
