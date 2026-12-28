package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.capability.ToolSources

/**
 * Pure projection behind "why am I being asked?" on the approval card. It states the policy basis
 * from the decision snapshot — never guesses from arguments and never adds a bypass.
 */
object ApprovalExplanation {
    data class Reason(val key: String, val arg: String? = null)
    enum class UndoHint { UNDOABLE, IRREVERSIBLE, NONE }

    /** Tools whose result is a Change card backed by UndoLedger (SystemTools.change/toggled). */
    private val UNDOABLE_TOOLS = setOf(
        "sound_mode", "volume_set", "dnd_set", "brightness_set", "flashlight",
        "wifi_toggle", "bluetooth_toggle", "mobile_data_toggle", "setting_put",
    )
    private val IRREVERSIBLE_TOOLS = setOf(
        "file_delete_confirm", "archive_extract", "sms_send", "notification_reply",
        "share_to_app", "app_send_intent", "clipboard_set",
    )

    /**
     * Label only. This never changes a gate; it tells the approver whether the result card
     * offers Undo, or that the action cannot be put back.
     */
    fun undoHint(a: PendingApproval): UndoHint = when {
        a.toolName in UNDOABLE_TOOLS -> UndoHint.UNDOABLE
        a.outward || a.risk == Risk.dangerous || a.toolName in IRREVERSIBLE_TOOLS -> UndoHint.IRREVERSIBLE
        else -> UndoHint.NONE
    }

    /** Data-flow note for the approval card: where the content comes from and what is retained. */
    fun privacyFlow(tool: String, outward: Boolean): String = when {
        tool in ApprovalEligibility.UNRESTRICTED_TOOLS -> "shell"
        outward -> "outward"
        ToolSources.sourceOf(tool) == "local_structured" || ToolSources.sourceOf(tool) == "local_notes" -> "local"
        ToolSources.sourceOf(tool) == "external_media" -> "media"
        else -> "text"
    }

    fun reasons(a: PendingApproval): List<Reason> = buildList {
        if (a.risk == Risk.dangerous || a.risk == Risk.sensitive) add(Reason("risk", a.risk.name))
        // Free-form shell channels are one combined policy fact (unrestricted + egress-capable +
        // unverifiable + no finality sink). One accurate reason replaces four overlapping alarms;
        // the gate itself is unchanged.
        if (a.unrestricted) add(Reason("unrestricted_shell"))
        else {
            if (a.outward) add(Reason("outward"))
            if (!a.finalitySink) add(Reason("no_finality"))
            if (!a.preflightVerifiable) add(Reason("unverifiable"))
        }
        if (a.unrestricted && a.outward) add(Reason("shell_outward"))
        if (a.untrusted) add(Reason("untrusted", a.untrustedSources.sorted().take(4).joinToString(", ") { source ->
            val sum = a.untrustedSummaries[source]?.let { " ($it)" }.orEmpty()
            "$source$sum"
        }))
        if (a.contentSource in setOf("local_structured", "local_notes", "external_media")) add(Reason("source", a.contentSource))
        if (a.target != null && a.target.level != ScreenTargetPolicy.Level.UNKNOWN)
            add(Reason("target", a.target.level.name + ": " + a.target.display.orEmpty()))
        if (a.ruleId != null) add(Reason("rule", a.ruleId))
        if (a.scope == null) add(Reason("no_scope"))
        else if (a.scope.resource == ScopeKey.ANY) add(Reason("whole_tool"))
        when (undoHint(a)) {
            UndoHint.UNDOABLE -> add(Reason("undoable"))
            UndoHint.IRREVERSIBLE -> add(Reason("irreversible"))
            UndoHint.NONE -> Unit
        }
    }
}
