package io.github.jackwener.dsh.core.proactive

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * B07 R1 deterministic source guards for the wiring the pure tests cannot reach: the highlight must
 * die with its window (P1-1), the companion RPC must be single-flight with a truthful `pending`
 * (P1-2), the guide surfaces must be ≥48dp touch targets (P1-3), guide clears companion surfaces
 * first (P2-1), failure logs carry no payload (P2-4), and the original-index filter matches the
 * payload filter (P2-3). Reverting any of these in the source turns the matching assertion red.
 */
class ProactiveCoordinatorGuardsTest {
    private fun src(rel: String) = java.io.File("src/main/java/$rel").readText()

    private fun coordinator() = src("io/github/jackwener/dsh/service/ProactiveCoordinator.kt")
    private fun service() = src("io/github/jackwener/dsh/service/DshAccessibilityService.kt")
    private fun quick() = src("io/github/jackwener/dsh/feature/quick/QuickActivity.kt")

    // ---- P1-1: the highlight/chip follow the window ----

    @Test fun `window state changes reach the coordinator as window changes, content as pulses`() {
        val s = service()
        assertTrue(s.contains("TYPE_WINDOW_STATE_CHANGED) ProactiveEvents.onWindowChanged(p) else ProactiveEvents.pulse()"))
    }

    @Test fun `onWindowChanged hides overlays anchored to another window and tracks anchors`() {
        val c = coordinator()
        assertTrue(c.contains("fun onWindowChanged(pkg: String?)"))
        assertTrue(c.contains("pkg != chipPkg && pkg != highlightPkg"))
        // The anchors are maintained where the views are added and removed.
        assertTrue(c.contains("chipPkg = active.pkg"))
        assertTrue(c.contains("highlightPkg = pkg"))
        assertTrue(c.contains("chipPkg = null"))
        assertTrue(c.contains("highlightPkg = null"))
    }

    @Test fun `a locked or dark screen hides the overlays instead of arming a pulse`() {
        val c = coordinator()
        assertTrue(c.contains("if (!screenOn || locked) { hideChip(); hideHighlight(); return }"))
    }

    // ---- P1-2: the companion RPC is single-flight with a truthful pending ----

    @Test fun `consider is single-flight and reads the real pending state`() {
        val c = coordinator()
        assertTrue(c.contains("pending = flight.inFlight()"))
        assertTrue(c.contains("if (!flight.tryEnter()) return"))
        assertTrue(c.contains("finally {\n            flight.exit()"))
    }

    @Test fun `a suggestion that became ignored or nevered mid-flight never surfaces`() {
        val c = coordinator()
        assertTrue(c.contains("ProactivePolicy.neverKey(pkg) in latest.proactiveNever"))
        assertTrue(c.contains("!ProactivePolicy.canSuggest(stats.budget, System.currentTimeMillis())"))
    }

    // ---- P1-3: 48dp touch targets on the guide surfaces ----

    private fun has48dp(source: String, marker: String): Boolean {
        val at = source.indexOf(marker)
        if (at < 0) return false
        // The modifier chain sits in the statement before the pressable call: scan the ~400 chars
        // leading up to it for the minimum-height constraint.
        return source.substring(maxOf(0, at - 400), at).contains("heightIn(min = DshSize.Touch)")
    }

    @Test fun `guide entry and card actions are at least 48dp touch targets`() {
        val q = quick()
        assertTrue(has48dp(q, "pressable({ requestGuide(composer.text) }"))
        assertTrue(has48dp(q, "pressable({ adoptGuide(g) }"))
        assertTrue(has48dp(q, "pressable({ closeGuide(g) }"))
    }

    // ---- P2-1 / P2-3 / P2-4 ----

    @Test fun `guide clears companion surfaces before asking the model`() {
        val c = coordinator()
        val guide = c.substringAfter("suspend fun guide(")
        val body = guide.substringBefore("private suspend fun request(")
        assertTrue(body.contains("hideChip()"))
        assertTrue(body.contains("hideHighlight()"))
    }

    @Test fun `original indexes live beside the payload filter and match it`() {
        val policy = src("io/github/jackwener/dsh/core/proactive/ProactivePolicy.kt")
        assertTrue(policy.contains("fun originalIndexes(elements: List<UiElement>): List<Int>"))
        assertTrue(policy.contains("filter { !it.value.system && !it.value.password }"))
        assertFalse(coordinator().contains("private fun originalIndexes"))
    }

    @Test fun `failures log only the error type, never a payload`() {
        val c = coordinator()
        assertFalse(c.contains("\"proactive suggest failed\", e"))
        assertTrue(c.contains("proactive suggest failed: \${e.javaClass.simpleName}"))
    }
}
