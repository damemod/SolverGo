package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.Risk

/**
 * Hard authorization boundary for presets and session grants. Pure JVM: no Android/Room dependency.
 *
 * Automation writes create, replace or delete unattended authority (a rule can later run while the
 * phone is locked). They therefore always need their own explicit approval card: Full / Ask,
 * session grants and automation whitelists must not silently mint or revoke that authority.
 */
object ApprovalPolicy {
    val AUTOMATION_WRITE_TOOLS = setOf("rule_create", "rule_update", "rule_delete")

    fun needsExplicitCard(tool: String): Boolean = tool in AUTOMATION_WRITE_TOOLS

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
            PermissionPreset.Full -> !outward && !presetOnce && risk != Risk.dangerous && (!unrestricted || unrestrictedOptIn)
            PermissionPreset.Ask -> !outward && !presetOnce && (risk == Risk.sensitive || risk == Risk.read) && (!unrestricted || unrestrictedOptIn)
        }
    }
}
