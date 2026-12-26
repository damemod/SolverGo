package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.capability.ToolSources

/**
 * Pure projection behind "why am I being asked?" on the approval card. It states the policy basis
 * from the decision snapshot — never guesses from arguments and never adds a bypass.
 */
object ApprovalExplanation {
    data class Reason(val key: String, val arg: String? = null)

    /** Data-flow note for the approval card: where the content comes from and what is retained. */
    fun privacyFlow(tool: String, outward: Boolean): String = when {
        outward -> "outward"
        ToolSources.sourceOf(tool) == "local_structured" || ToolSources.sourceOf(tool) == "local_notes" -> "local"
        ToolSources.sourceOf(tool) == "external_media" -> "media"
        else -> "text"
    }

    fun reasons(a: PendingApproval): List<Reason> = buildList {
        if (a.risk == Risk.dangerous || a.risk == Risk.sensitive) add(Reason("risk", a.risk.name))
        if (a.outward) add(Reason("outward"))
        if (!a.finalitySink) add(Reason("no_finality"))
        if (a.unrestricted) add(Reason("unrestricted"))
        if (a.untrusted) add(Reason("untrusted"))
        if (!a.preflightVerifiable) add(Reason("unverifiable"))
        if (a.ruleId != null) add(Reason("rule", a.ruleId))
        if (a.scope == null) add(Reason("no_scope"))
        else if (a.scope.resource == ScopeKey.ANY) add(Reason("whole_tool"))
    }
}
