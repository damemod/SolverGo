package io.github.jackwener.dsh.core.session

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
            policy.contains("!outward && !presetOnce && risk != Risk.dangerous && (!unrestricted || unrestrictedOptIn)"))
        assertTrue("session grants must go through the delegation predicate",
            src.contains("sessionGranted = sessionGrants.allows(sessionId, ctx.scope) != null") &&
                File("src/main/java/io/github/jackwener/dsh/core/session/PermissionGate.kt").readText()
                    .contains("if (q.canDelegate && !q.outward && !ApprovalPolicy.needsExplicitCard(tool) && q.sessionGranted)"))
        assertTrue("AllowSession button must require the delegation predicate", src.contains("val canAlways = ctx.canDelegate"))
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
        assertTrue("approval card must show the warning", card.contains("R.string.approval_unrestricted_note"))
    }
}
