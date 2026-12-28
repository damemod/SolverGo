package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.Risk

/**
 * The single decision table for "may this call proceed without asking the user?".
 *
 * Before this type the precedence lived inline in [SessionStore.approve] (presets, then session
 * grants, then ratified calls), so different layers could drift and no test could see the whole
 * order at once. Every interactive approval now asks [decide] once; side effects (audit, binding,
 * grant lookup) stay at the call site, and every layer's guard remains explicit here:
 *
 *  1. an allow from the current preset wins;
 *  2. under ReadOnly a non-allowed call is rejected (never offered a card);
 *  3. a task-scoped grant (the same card's "this kind, for this task") applies only when the call
 *     is delegable and not an automation write;
 *  4. a session scope grant applies only when the call is delegable and not an automation write;
 *  5. a user-ratified exact call (experience) applies only outside ReadOnly and when the caller
 *     has already re-checked its exact-call predicate;
 *  6. otherwise the user sees a card.
 *
 * The unattended rule path is separate and stricter: a rule may only use non-dangerous tools and
 * may never mint new unattended authority.
 */
object PermissionGate {
    enum class Source { PRESET, SESSION_GRANT, INTENT_GRANT, APPROVED_CALL, TRUSTED_SCREEN_TARGET }

    data class Query(
        val preset: PermissionPreset,
        val risk: Risk,
        val outward: Boolean,
        val presetOnce: Boolean,
        val unrestricted: Boolean,
        val unrestrictedOptIn: Boolean,
        val canDelegate: Boolean,
        val sessionGranted: Boolean,
        val approvedCallMatched: Boolean,
        val screenTargetTrusted: Boolean = false,
        /** Task-scoped grant (see [IntentGrants]) covering this call's scope. */
        val intentGranted: Boolean = false,
    )

    sealed interface Decision {
        data class Allow(val source: Source) : Decision
        data object Reject : Decision
        data object Card : Decision
    }

    fun decide(tool: String, q: Query): Decision {
        val presetAllows = ApprovalPolicy.presetAutoAllows(
            tool, q.preset, q.risk, q.outward, q.presetOnce, q.unrestricted, q.unrestrictedOptIn,
        )
        if (presetAllows) return Decision.Allow(Source.PRESET)
        if (q.preset == PermissionPreset.ReadOnly) return Decision.Reject
        // User-explicit, session-scoped, revocable trust in one structural screen target.
        // Never applies to dangerous/outward/unrestricted calls or to bare coordinates.
        if (q.screenTargetTrusted && tool == "screen_tap" && !q.outward && !q.unrestricted &&
            q.risk != Risk.dangerous) {
            return Decision.Allow(Source.TRUSTED_SCREEN_TARGET)
        }
        if (q.canDelegate && !q.outward && !ApprovalPolicy.needsExplicitCard(tool) && q.intentGranted) {
            return Decision.Allow(Source.INTENT_GRANT)
        }
        if (q.canDelegate && !q.outward && !ApprovalPolicy.needsExplicitCard(tool) && q.sessionGranted) {
            return Decision.Allow(Source.SESSION_GRANT)
        }
        if (!q.outward && q.approvedCallMatched) {
            return Decision.Allow(Source.APPROVED_CALL)
        }
        return Decision.Card
    }

    /** Unattended rules may only use tools that are neither dangerous nor automation-authority writes. */
    fun unattendedAllows(tool: String, risk: Risk): Boolean =
        !ApprovalPolicy.needsExplicitCard(tool) && risk != Risk.dangerous &&
            !OutwardClassification.alwaysOutward(tool)

    /** Tools a rule spec must not whitelist: dangerous tools and automation-authority writes. */
    fun blockedUnattendedTools(names: Collection<String>, riskOf: (String) -> Risk?): Set<String> =
        names.filter { name ->
            ApprovalPolicy.needsExplicitCard(name) || riskOf(name) == Risk.dangerous ||
                OutwardClassification.alwaysOutward(name)
        }.toSet()
}
