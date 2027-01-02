package io.github.jackwener.dsh.core.proactive

import io.github.jackwener.dsh.core.capability.UiElement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B07 只读主动引导: the pure gates. Sensitive packages and password pages must skip, the payload
 * stays bounded and redacted, the model's answer may only point at this snapshot's ids, and the
 * budget/backoff/counters behave as specified (§4/§6). No Android classes — the coordinator's
 * overlay work is UI/manual-verified.
 */
class ProactivePolicyTest {
    private val self = "io.github.jackwener.dsh"

    private fun el(text: String? = null, desc: String? = null, flags: List<String> = emptyList(),
                   editable: Boolean = false, system: Boolean = false, password: Boolean = false) =
        UiElement("Button", text, desc, null, 0, 0, 0, flags, editable, system, password)

    // ---- package / page filters ----

    @Test fun `excluded packages cover dsh, systemui and permission controllers`() {
        for (pkg in listOf(null, self, "$self.foo", "com.android.systemui", "com.android.permissioncontroller",
                "com.google.android.permissioncontroller")) assertTrue(ProactivePolicy.excluded(pkg, self))
        assertFalse(ProactivePolicy.excluded("com.shop.app", self))
        assertFalse(ProactivePolicy.excluded("io.github.jackwener.dshfan", self)) // prefix must not over-match
    }

    @Test fun `a password page skips entirely`() {
        assertTrue(ProactivePolicy.hasPasswordField(listOf(el("余额"), el(password = true))))
        assertFalse(ProactivePolicy.hasPasswordField(listOf(el("余额"))))
    }

    // ---- payload: app-window only, redacted, bounded ----

    @Test fun `payload drops system elements and redacts text and desc`() {
        val regexes = io.github.jackwener.dsh.core.capability.ScreenPrivacy.compile(listOf("138\\d{8}"))
        val elements = listOf(
            el(system = true, text = "status bar"),
            el("call 13800138000"), el(desc = "order 13800138001", flags = listOf("click")),
            el(password = true, text = null), // blank already at the read site; the flag skips the page earlier
        )
        val payload = ProactivePolicy.payload(elements, regexes)
        assertEquals(2, payload.size)
        assertEquals(0, payload[0].id)
        assertEquals(1, payload[1].id)
        assertTrue(payload[0].text!!.contains(io.github.jackwener.dsh.core.capability.ScreenPrivacy.REDACTED))
        assertFalse(payload[0].text!!.contains("13800138000"))
        assertTrue(payload[1].desc!!.contains("REDACTED"))
        assertEquals(listOf("click"), payload[1].flags)
    }

    @Test fun `payload caps elements and total text`() {
        val many = (0 until 100).map { el("row $it") }
        assertTrue(ProactivePolicy.payload(many, emptyList()).size == ProactivePolicy.MAX_ELEMENTS)
        val long = (0 until 40).map { el("字".repeat(120)) }
        assertTrue(ProactivePolicy.payload(long, emptyList()).size < 40) // 4000-char total budget stops first
    }

    // ---- model answer parsing ----

    private fun res(suggestionJson: String?): kotlinx.serialization.json.JsonObject =
        buildJsonObject { put("suggestion", suggestionJson?.let { Json.parseToJsonElement(it) } ?: kotlinx.serialization.json.JsonNull) }

    @Test fun `parse accepts a valid suggestion and drops unknown node ids`() {
        val ok = ProactivePolicy.parse(res("""{"say":"点底部「我的」","targetNodeId":2,"why":"入口","confidence":0.8}"""), 0..3)
        assertEquals("点底部「我的」", ok?.say)
        assertEquals(2, ok?.target)
        assertEquals("入口", ok?.why)
        assertEquals(0.8, ok?.confidence)
        // Unknown or out-of-range ids: the sentence stays, the pointer goes.
        assertNull(ProactivePolicy.parse(res("""{"say":"试试搜索","targetNodeId":99}"""), 0..3)?.target)
        assertNull(ProactivePolicy.parse(res("""{"say":"试试搜索","targetNodeId":-1}"""), 0..3)?.target)
        // A decline is valid; extra fields, wrong shapes and empty say are not.
        assertNull(ProactivePolicy.parse(res(null), 0..3))
        assertNull(ProactivePolicy.parse(res("""{"say":"点这里","tools":["tap"]}"""), 0..3))
        assertNull(ProactivePolicy.parse(res("""{"say":""}"""), 0..3))
        // With no ids at all the sentence still passes; it just cannot point anywhere.
        assertNull(ProactivePolicy.parse(res("""{"say":"好的","targetNodeId":0}"""), IntRange.EMPTY)?.target)
        assertNull(ProactivePolicy.parse(buildJsonObject { put("other", 1) }, 0..3))
        assertNull(ProactivePolicy.parse(null, 0..3))
        // Out-of-range confidence is dropped but a valid say still passes; say clips to the cap.
        val odd = ProactivePolicy.parse(res("""{"say":"${"字".repeat(200)}","confidence":1.5}"""), 0..3)!!
        assertEquals(ProactivePolicy.SAY_MAX, odd.say.length)
        assertNull(odd.confidence)
    }

    // ---- salience gate ----

    private fun salience(budget: ProactivePolicy.Budget = ProactivePolicy.Budget.NONE,
                         never: Set<String> = emptySet(), pkg: String? = "com.shop.app",
                         companionOn: Boolean = true, stableMs: Long = ProactivePolicy.STABLE_MS,
                         imeShown: Boolean = false, focusedEditable: Boolean = false, password: Boolean = false,
                         blocked: Boolean = false, pending: Boolean = false) = ProactivePolicy.Salience(
        companionOn = companionOn, ballOn = true, screenOn = true, locked = false, pkg = pkg, self = self,
        imeShown = imeShown, focusedEditable = focusedEditable, password = password, blocked = blocked,
        pending = pending, never = never, budget = budget, stableMs = stableMs, now = 1_000_000L)

    @Test fun `salience requires every gate`() {
        assertTrue(ProactivePolicy.salient(salience()))
        assertFalse(ProactivePolicy.salient(salience(companionOn = false)))
        assertFalse(ProactivePolicy.salient(salience(pkg = null)))
        assertFalse(ProactivePolicy.salient(salience(pkg = self)))
        assertFalse(ProactivePolicy.salient(salience(pkg = "com.android.systemui")))
        assertFalse(ProactivePolicy.salient(salience(imeShown = true)))
        assertFalse(ProactivePolicy.salient(salience(focusedEditable = true)))
        assertFalse(ProactivePolicy.salient(salience(password = true)))
        assertFalse(ProactivePolicy.salient(salience(blocked = true)))
        assertFalse(ProactivePolicy.salient(salience(pending = true)))
        assertFalse(ProactivePolicy.salient(salience(stableMs = ProactivePolicy.STABLE_MS - 1)))
    }

    @Test fun `salience honours per-app never and the budget`() {
        val pkg = "com.shop.app"
        assertTrue(ProactivePolicy.salient(salience(never = setOf("com.other.app"))))
        assertFalse(ProactivePolicy.salient(salience(never = setOf(ProactivePolicy.neverKey(pkg)))))
        // Budget exhausted: no suggestion even though everything else passes.
        val full = ProactivePolicy.onShown(ProactivePolicy.onShown(ProactivePolicy.onShown(ProactivePolicy.onShown(
            ProactivePolicy.Budget.NONE, 3_600_000L), 3_600_000L + 1), 3_600_000L + 2), 3_600_000L + 3)
        assertFalse(ProactivePolicy.salient(salience(budget = full)))
        val now = 3_600_000L + ProactivePolicy.HOUR_MS // hour rolled over: the hour counter reset
        assertTrue(ProactivePolicy.canSuggest(full, now))
    }

    // ---- budget transitions ----

    @Test fun `budget paces shows, cools down after ignores and silences after two`() {
        var b = ProactivePolicy.Budget.NONE
        val t0 = 100_000L
        b = ProactivePolicy.onShown(b, t0)
        assertFalse(ProactivePolicy.canSuggest(b, t0 + 1000)) // one-minute gap
        assertTrue(ProactivePolicy.canSuggest(b, t0 + ProactivePolicy.MIN_GAP_MS))
        b = ProactivePolicy.onIgnored(b, t0 + ProactivePolicy.MIN_GAP_MS)
        assertFalse(ProactivePolicy.canSuggest(b, t0 + ProactivePolicy.MIN_GAP_MS + 1)) // 30 min cooldown
        assertTrue(ProactivePolicy.canSuggest(b, t0 + ProactivePolicy.MIN_GAP_MS + ProactivePolicy.IGNORE_COOLDOWN_MS))
        b = ProactivePolicy.onAdopted(b) // adoption resets streak + cooldown
        assertEquals(0, b.ignoreStreak)
        assertEquals(0L, b.cooldownUntil)
        b = ProactivePolicy.onIgnored(b, t0 + 200_000L)
        b = ProactivePolicy.onIgnored(b, t0 + 200_000L + ProactivePolicy.IGNORE_COOLDOWN_MS)
        assertEquals(2, b.ignoreStreak)
        // Two consecutive ignores: silent for 24 h, past even the 30-min cooldown.
        assertFalse(ProactivePolicy.canSuggest(b, t0 + 200_000L + ProactivePolicy.IGNORE_COOLDOWN_MS + 1))
        assertTrue(ProactivePolicy.canSuggest(b, t0 + 200_000L + ProactivePolicy.IGNORE_COOLDOWN_MS + ProactivePolicy.SILENCE_MS))
    }

    // ---- stats encode/decode + rates ----

    @Test fun `stats round-trip with budget and rates`() {
        var s = ProactivePolicy.Stats()
        s = ProactivePolicy.bump(s, ProactivePolicy.MODE_COMPANION, "com.shop.app", ProactivePolicy.SHOWN)
        s = ProactivePolicy.bump(s, ProactivePolicy.MODE_COMPANION, "com.shop.app", ProactivePolicy.SHOWN)
        s = ProactivePolicy.bump(s, ProactivePolicy.MODE_COMPANION, "com.shop.app", ProactivePolicy.ADOPTED)
        s = ProactivePolicy.bump(s, ProactivePolicy.MODE_GUIDE, "com.shop.app", ProactivePolicy.IGNORED)
        s = s.copy(budget = ProactivePolicy.onShown(s.budget, 42L))
        val back = ProactivePolicy.decode(ProactivePolicy.encode(s))
        assertEquals(s, back)
        assertEquals(50, ProactivePolicy.adoptionRate(back))
        assertEquals(0, ProactivePolicy.disturbRate(back))
        assertNull(ProactivePolicy.adoptionRate(ProactivePolicy.Stats()))
        val ignoredTwice = ProactivePolicy.bump(ProactivePolicy.bump(
            ProactivePolicy.bump(s, ProactivePolicy.MODE_COMPANION, "com.shop.app", ProactivePolicy.IGNORED),
            ProactivePolicy.MODE_COMPANION, "com.shop.app", ProactivePolicy.NEVER),
            ProactivePolicy.MODE_COMPANION, "com.shop.app", ProactivePolicy.SHOWN)
        assertEquals(66, ProactivePolicy.disturbRate(ignoredTwice)) // 2/3 dismissed, rounded down
    }

    @Test fun `stats decode tolerates garbage and prunes over the cap`() {
        assertEquals(ProactivePolicy.Stats(), ProactivePolicy.decode(null))
        assertEquals(ProactivePolicy.Stats(), ProactivePolicy.decode("not json"))
        assertEquals(ProactivePolicy.Stats(), ProactivePolicy.decode("""{"counts":{"a|b|shown":"x"}}"""))
        var s = ProactivePolicy.Stats()
        for (i in 0 until ProactivePolicy.MAX_KEYS + 10) s = ProactivePolicy.bump(s, ProactivePolicy.MODE_COMPANION, "app$i", ProactivePolicy.SHOWN)
        assertTrue(s.counts.size <= ProactivePolicy.MAX_KEYS)
    }

    @Test fun `elements json matches the engine contract shape`() {
        val arr = ProactivePolicy.elementsJson(listOf(
            ProactivePolicy.Element(0, "Button", "点我", null, listOf("click"), false),
            ProactivePolicy.Element(1, "EditText", null, "phone", listOf("edit", "focused"), true)))
        val o = Json.parseToJsonElement(arr.toString())
        assertEquals("""[{"id":0,"cls":"Button","text":"点我","flags":["click"],"editable":false},{"id":1,"cls":"EditText","desc":"phone","flags":["edit","focused"],"editable":true}]""", o.toString())
    }

    // ---- R1 fixes: originalIndexes parity and the single-flight gate ----

    @Test fun `original indexes filter exactly like the payload`() {
        val els = listOf(el("点我"), el(system = true), el(password = true), el(desc = "备注"))
        assertEquals(listOf(0, 3), ProactivePolicy.originalIndexes(els))
        assertEquals(emptyList<Int>(), ProactivePolicy.originalIndexes(listOf(el(system = true), el(password = true))))
    }

    @Test fun `single flight admits one caller and resets on exit`() {
        val f = ProactivePolicy.SingleFlight()
        assertTrue(f.tryEnter())
        assertTrue(f.inFlight())
        assertFalse(f.tryEnter()) // a second pulse while the model call runs is refused
        f.exit()
        assertFalse(f.inFlight())
        assertTrue(f.tryEnter()) // released in the finally, the next suggestion may fire
        f.exit()
    }
}
