package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.Risk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 双通道门禁的确定性源码守卫：不受限工具默认逐次弹卡、知情开启后按权限档、
 * 且永不发放 AllowSession（finality_sink=false）。退回旧逻辑时这些断言会真红。
 */
class UnrestrictedToolsTest {
    @Test fun `unrestricted tools cannot get a session grant or preset fast path by default`() {
        val src = File("src/main/java/io/github/jackwener/dsh/core/session/SessionStore.kt").readText()
        val context = File("src/main/java/io/github/jackwener/dsh/core/session/ApprovalContext.kt").readText()
        val eligibility = File("src/main/java/io/github/jackwener/dsh/core/session/ApprovalEligibility.kt").readText()
        val policy = File("src/main/java/io/github/jackwener/dsh/core/session/ApprovalPolicy.kt").readText()
        assertTrue("free shell channels must be listed", eligibility.contains("\"adb_shell\", \"termux_run\""))
        assertTrue("engine shell tools must be listed", eligibility.contains("\"bash\", \"pwsh\", \"terminal_send\", \"terminal_open\""))
        assertTrue("preset auto-allow must respect informed opt-in",
            policy.contains("(!unrestricted || unrestrictedOptIn)"))
        assertTrue("Full preset must not auto-allow onceOnly calls",
            policy.contains("!presetOnce && risk != Risk.dangerous &&") &&
                policy.contains("(!outward || (unrestricted && unrestrictedOptIn))"))
        assertTrue("session grants must go through the delegation predicate",
            src.contains("sessionGranted = ctx.canDelegate && sessionGrants.allows(sessionId, ctx.scope) != null") &&
                File("src/main/java/io/github/jackwener/dsh/core/session/PermissionGate.kt").readText()
                    .contains("if (q.canDelegate && !q.outward && !ApprovalPolicy.needsExplicitCard(tool) && q.sessionGranted)"))
        assertTrue("AllowSession button must require the delegation predicate", src.contains("val canAlways = ctx.canDelegate"))
        assertTrue("AllowSession must use the same predicate at decision time",
            src.contains("ctx.canGrantSession(flowOf(sessionId).value.untrustedSinceUser)"))
        assertTrue("card must show unrestricted warning", src.contains("unrestricted = ctx.unrestricted,"))
        assertTrue("untrusted turns must block delegation", src.contains("untrusted = live.untrustedSinceUser,") &&
            eligibility.contains("if (risk == Risk.dangerous || untrusted || !semanticOk) return false"))
        assertTrue("AllowSession must re-check delegation at decision time", src.contains("if (delegateNow && recorded) sessionGrants.grant"))
        assertTrue("the approval snapshot carries the opt-in predicate", context.contains("val unrestrictedOptIn = unrestricted && fullCapability"))
    }

    @Test fun `informed opt-in defaults off and carries a warning`() {
        val model = File("src/main/java/io/github/jackwener/dsh/core/session/Model.kt").readText()
        assertTrue("per-session full capability must be a tri-state override", model.contains("val fullCapabilityOverride: Boolean? = null"))
        val settings = File("src/main/java/io/github/jackwener/dsh/core/data/SettingsRepository.kt").readText()
        assertTrue("global default full capability must default off", settings.contains("val defaultFullCapability: Boolean = false"))
        val store = File("src/main/java/io/github/jackwener/dsh/core/session/SessionStore.kt").readText()
        val context = File("src/main/java/io/github/jackwener/dsh/core/session/ApprovalContext.kt").readText()
        assertTrue("unset session override follows the global default",
            store.contains("val fullCapability = live.fullCapabilityOverride ?: settings.current().defaultFullCapability"))
        assertTrue("full capability only gates the unrestricted preset path",
            context.contains("val unrestrictedOptIn = unrestricted && fullCapability"))
        assertTrue("ReadOnly must clear the full-capability switch",
            store.contains("fullCapabilityOverride = if (preset == PermissionPreset.ReadOnly) false else it.fullCapabilityOverride"))
        val card = File("src/main/java/io/github/jackwener/dsh/feature/conversation/Slots.kt").readText()
        assertTrue("approval card must explain the unrestricted shell policy in one reason block",
            card.contains("ApprovalExplanation.Reason") && card.contains("why_unrestricted_shell"))
    }

    @Test fun `full capability opt-in makes shell follow the Full preset without other outward grants`() {
        val shell = "adb_shell"
        val outward = true
        assertFalse(ApprovalPolicy.presetAutoAllows(shell, PermissionPreset.Full, Risk.write, outward, false, true, false))
        assertTrue(ApprovalPolicy.presetAutoAllows(shell, PermissionPreset.Full, Risk.write, outward, false, true, true))
        assertFalse("dangerous shell calls still confirm",
            ApprovalPolicy.presetAutoAllows(shell, PermissionPreset.Full, Risk.dangerous, outward, false, true, true))
        assertFalse("other outward tools never inherit the shell opt-in",
            ApprovalPolicy.presetAutoAllows("sms_send", PermissionPreset.Full, Risk.dangerous, outward, false, false, true))
        assertFalse("Ask preset stays read/sensitive only",
            ApprovalPolicy.presetAutoAllows(shell, PermissionPreset.Ask, Risk.write, false, false, true, true))
        assertFalse("ReadOnly never auto-allows outward shell",
            ApprovalPolicy.presetAutoAllows(shell, PermissionPreset.ReadOnly, Risk.read, outward, false, true, true))
        val decision = PermissionGate.decide(shell, PermissionGate.Query(
            preset = PermissionPreset.Full, risk = Risk.write, outward = outward,
            presetOnce = false, unrestricted = true, unrestrictedOptIn = true,
            canDelegate = false, sessionGranted = false, approvedCallMatched = false,
        ))
        assertEquals(PermissionGate.Decision.Allow(PermissionGate.Source.PRESET), decision)
    }
}
