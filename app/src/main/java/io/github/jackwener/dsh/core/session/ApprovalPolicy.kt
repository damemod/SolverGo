package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.Risk

/**
 * Hard authorization boundary for presets and session grants. Pure JVM: no Android/Room dependency.
 *
 * Automation writes create, replace or delete unattended authority (a rule can later run while the
 * phone is locked). They therefore always need their own explicit approval card: Full / Ask,
 * session grants and automation whitelists must not silently mint or revoke that authority.
 *
 * Under Full the informed full-capability opt-in (`unrestricted && unrestrictedOptIn`) makes the
 * free-form shell channels follow the preset — including their egress capability, which cannot be
 * statically distinguished from local commands at the app boundary. It never extends to other
 * outward tools, never overrides [PermissionPreset.ReadOnly], and never auto-allows dangerous calls.
 */
object ApprovalPolicy {
    val AUTOMATION_WRITE_TOOLS = setOf("rule_create", "rule_update", "rule_delete")

    /** Tools that always need their own card: automation-authority writes and plan approval itself. */
    fun needsExplicitCard(tool: String): Boolean = tool in AUTOMATION_WRITE_TOOLS || tool == TaskPlan.UID

    /**
     * Tool-level guard shared by every task-scoped/session-scoped grant and by a plan predicate:
     * never for a dangerous, unverifiable, free-form shell, outward-by-name or explicit-card tool.
     * One predicate so a card's rungs and a plan's items cannot drift apart.
     */
    fun grantableTool(tool: String, risk: Risk, finalitySink: Boolean, preflightVerifiable: Boolean): Boolean =
        risk != Risk.dangerous && finalitySink && preflightVerifiable &&
            tool !in ApprovalEligibility.UNRESTRICTED_TOOLS && !needsExplicitCard(tool) &&
            !OutwardClassification.alwaysOutward(tool)

    fun presetAutoAllows(
        tool: String,
        preset: PermissionPreset,
        risk: Risk,
        outward: Boolean,
        presetOnce: Boolean,
        unrestricted: Boolean,
        unrestrictedOptIn: Boolean,
    ): Boolean {
        if (needsExplicitCard(tool)) return false
        return when (preset) {
            PermissionPreset.ReadOnly -> risk == Risk.read && !outward
            PermissionPreset.Full -> !presetOnce && risk != Risk.dangerous &&
                (!unrestricted || unrestrictedOptIn) &&
                (!outward || (unrestricted && unrestrictedOptIn))
            PermissionPreset.Ask -> !outward && !presetOnce && (risk == Risk.sensitive || risk == Risk.read) && (!unrestricted || unrestrictedOptIn)
        }
    }
}

/** Result of replaying recent preset-only audit metadata against a proposed preset; no tool runs. */
data class PresetSimulation(
    val sampled: Int,
    val newlyAllowed: Int,
    val newlyBlocked: Int,
    /** Distinct tools whose auto-allow verdict changes; capped for display. */
    val affectedTools: List<String> = emptyList(),
)

/**
 * Uses the same [ApprovalPolicy.presetAutoAllows] as live decisions; only metadata is read.
 * When [sessionId] is given, replays only that session's decisions instead of the whole ledger.
 */
fun simulatePresetChange(
    entries: List<AuditEntry>,
    from: PermissionPreset,
    to: PermissionPreset,
    sessionId: String? = null,
): PresetSimulation {
    var sampled = 0; var newlyAllowed = 0; var newlyBlocked = 0
    val affected = LinkedHashSet<String>()
    entries.forEach { e ->
        if (sessionId != null && e.sessionId != sessionId) return@forEach
        if (e.scope != ApprovalAudit.SCOPE_PRESET || e.stage == ApprovalAudit.STAGE_EXECUTE || e.tool.isBlank()) return@forEach
        val risk = Risk.entries.firstOrNull { it.name == e.risk } ?: return@forEach
        val outward = e.outward ?: return@forEach
        sampled++
        val old = ApprovalPolicy.presetAutoAllows(e.tool, from, risk, outward, false, false, false)
        val new = ApprovalPolicy.presetAutoAllows(e.tool, to, risk, outward, false, false, false)
        if (!old && new) { newlyAllowed++; affected += e.tool }
        if (old && !new) { newlyBlocked++; affected += e.tool }
    }
    return PresetSimulation(sampled, newlyAllowed, newlyBlocked, affected.take(8).toList())
}
