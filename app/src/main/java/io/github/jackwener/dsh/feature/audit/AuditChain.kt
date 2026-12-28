package io.github.jackwener.dsh.feature.audit

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.FilterPill
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.session.ApprovalAudit
import io.github.jackwener.dsh.core.session.ApprovalReconciler
import io.github.jackwener.dsh.core.session.AuditEntry

/**
 * One call's provenance chain: approval decision(s) followed by execution record(s), paired by
 * callId (session-scoped when sessionId is present). Entries without a callId stay standalone
 * rather than being guessed together.
 */
internal data class AuditChain(
    val key: String,
    val callId: String?,
    val tool: String,
    val approvals: List<AuditEntry>,
    val executions: List<AuditEntry>,
    val entries: List<AuditEntry>,
    val gaps: List<ApprovalReconciler.Kind>,
) {
    val time: Long get() = entries.maxOfOrNull { it.time } ?: 0L
    val sessionId: String get() = entries.firstOrNull { it.sessionId.isNotBlank() }?.sessionId.orEmpty()

    val state: AuditChainState get() {
        if (gaps.isNotEmpty()) return AuditChainState.Warning
        val approval = approvals.lastOrNull()
        val execution = executions.lastOrNull()
        // A record without a callId cannot be paired with an execution; report the decision itself
        // instead of implying a missing execution.
        if (callId == null && approval != null) {
            return if (approval.result == ApprovalAudit.RESULT_REJECTED) AuditChainState.Rejected
            else AuditChainState.Allowed
        }
        return when {
            approval == null -> when (execution?.result) {
                ApprovalAudit.EXEC_OK -> AuditChainState.Executed
                null -> AuditChainState.Warning
                else -> AuditChainState.ExecutionFailed
            }
            approval.result == ApprovalAudit.RESULT_REJECTED -> AuditChainState.Rejected
            execution == null -> AuditChainState.Pending
            execution.result == ApprovalAudit.EXEC_OK -> AuditChainState.Executed
            else -> AuditChainState.ExecutionFailed
        }
    }
}

internal enum class AuditChainState { Allowed, Rejected, Executed, ExecutionFailed, Pending, Warning }

/** Pure grouping used by both the session audit sheet and the global overview. */
internal fun auditChains(entries: List<AuditEntry>): List<AuditChain> {
    val groups = LinkedHashMap<String, MutableList<AuditEntry>>()
    entries.forEach { entry ->
        val callId = entry.callId?.takeIf { it.isNotBlank() }
        val key = if (callId != null) "${entry.sessionId}\u0000$callId" else "entry:${entry.key}"
        groups.getOrPut(key) { mutableListOf() }.add(entry)
    }
    return groups.map { (key, list) ->
        val ordered = list.sortedBy { it.time }
        val callId = ordered.firstNotNullOfOrNull { it.callId?.takeIf(String::isNotBlank) }
        val approvals = ordered.filter { it.stage != ApprovalAudit.STAGE_EXECUTE }
        val executions = ordered.filter { it.stage == ApprovalAudit.STAGE_EXECUTE }
        AuditChain(
            key = key,
            callId = callId,
            tool = approvals.lastOrNull()?.tool ?: ordered.last().tool,
            approvals = approvals,
            executions = executions,
            entries = ordered,
            gaps = ApprovalReconciler.reconcile(ordered).map { it.kind }.distinct(),
        )
    }.sortedByDescending { it.time }
}

@Composable
internal fun resultLabel(result: String): String = when (result) {
    ApprovalAudit.RESULT_ALLOWED_ONCE -> stringResource(R.string.audit_result_allowed_once)
    ApprovalAudit.RESULT_ALLOW_SESSION -> stringResource(R.string.audit_result_allow_session)
    ApprovalAudit.RESULT_ALLOW_INTENT -> stringResource(R.string.audit_result_allow_intent)
    ApprovalAudit.RESULT_REJECTED -> stringResource(R.string.audit_result_rejected)
    else -> result
}

@Composable
internal fun scopeLabel(scope: String): String = when (scope) {
    ApprovalAudit.SCOPE_UNATTENDED -> stringResource(R.string.audit_scope_unattended)
    ApprovalAudit.SCOPE_PRESET -> stringResource(R.string.audit_scope_preset)
    ApprovalAudit.SCOPE_SESSION_GRANT -> stringResource(R.string.audit_scope_session_grant)
    ApprovalAudit.SCOPE_INTENT_GRANT -> stringResource(R.string.audit_scope_intent_grant)
    ApprovalAudit.SCOPE_APPROVED_CALL -> stringResource(R.string.audit_scope_approved_call)
    ApprovalAudit.SCOPE_CARD -> stringResource(R.string.audit_scope_card)
    ApprovalAudit.SCOPE_EXECUTION -> stringResource(R.string.audit_scope_execution)
    else -> scope
}

@Composable
internal fun sourceLabel(source: String): String = when (source) {
    ApprovalAudit.SOURCE_ENGINE -> stringResource(R.string.audit_source_engine)
    ApprovalAudit.SOURCE_RULE_AGENT -> stringResource(R.string.audit_source_rule_agent)
    ApprovalAudit.SOURCE_RULE_STEPS -> stringResource(R.string.audit_source_rule_steps)
    ApprovalAudit.SOURCE_APP -> stringResource(R.string.audit_source_app)
    else -> source
}

@Composable
internal fun rejectReasonLabel(code: String): String = when (code) {
    "not_needed" -> stringResource(R.string.reject_reason_not_needed)
    "too_risky" -> stringResource(R.string.reject_reason_risky)
    "wrong_arguments" -> stringResource(R.string.reject_reason_wrong)
    else -> code
}

@Composable
internal fun gapLabel(kind: ApprovalReconciler.Kind): String = stringResource(when (kind) {
    ApprovalReconciler.Kind.MISSING_APPROVAL -> R.string.audit_gap_missing_approval
    ApprovalReconciler.Kind.APPROVED_NOT_EXECUTED -> R.string.audit_gap_approved_not_executed
    ApprovalReconciler.Kind.EXECUTION_FAILED -> R.string.audit_gap_execution_failed
    ApprovalReconciler.Kind.EXECUTED_AFTER_REJECT -> R.string.audit_gap_executed_after_reject
    ApprovalReconciler.Kind.TOOL_MISMATCH -> R.string.audit_gap_tool_mismatch
    ApprovalReconciler.Kind.DIGEST_MISMATCH -> R.string.audit_gap_digest_mismatch
    ApprovalReconciler.Kind.DUPLICATE_DECISION -> R.string.audit_gap_duplicate_decisions
    ApprovalReconciler.Kind.DUPLICATE_EXECUTION -> R.string.audit_gap_duplicate_executions
})

@Composable
internal fun execLabel(result: String): String = when (result) {
    ApprovalAudit.EXEC_OK -> stringResource(R.string.audit_exec_ok)
    ApprovalAudit.EXEC_ERROR -> stringResource(R.string.audit_exec_error)
    ApprovalAudit.EXEC_DENIED -> stringResource(R.string.audit_exec_denied)
    else -> result
}

@Composable
private fun stateLabel(state: AuditChainState): String = stringResource(when (state) {
    AuditChainState.Allowed -> R.string.audit_chain_status_allowed
    AuditChainState.Rejected -> R.string.audit_chain_status_rejected
    AuditChainState.Executed -> R.string.audit_chain_status_executed
    AuditChainState.ExecutionFailed -> R.string.audit_chain_status_failed
    AuditChainState.Pending -> R.string.audit_chain_status_pending
    AuditChainState.Warning -> R.string.audit_chain_status_warn
})

private fun stateTone(state: AuditChainState): Tone = when (state) {
    AuditChainState.Rejected, AuditChainState.ExecutionFailed -> Tone.Error
    AuditChainState.Executed, AuditChainState.Allowed -> Tone.Success
    AuditChainState.Warning -> Tone.Warn
    AuditChainState.Pending -> Tone.Neutral
}

@Composable
private fun entryDetails(entry: AuditEntry): String = listOfNotNull(
    scopeLabel(entry.scope),
    if (entry.ruleId != null) "rule #${entry.ruleId}" else stringResource(R.string.audit_preset, entry.preset),
    entry.source?.let { sourceLabel(it) },
    entry.risk?.let { stringResource(R.string.audit_risk, it) },
    if (entry.outward == true) stringResource(R.string.audit_outward) else null,
    entry.rejectReason?.let { stringResource(R.string.audit_reject_reason, rejectReasonLabel(it)) },
    entry.channel?.let { stringResource(R.string.audit_chain_channel, it) },
    entry.effectCode?.let { stringResource(R.string.audit_chain_effect, it) },
    entry.finalitySink?.let { stringResource(R.string.audit_chain_finality, stringResource(if (it) R.string.audit_chain_yes else R.string.audit_chain_no)) },
    entry.bindingMethod?.let { stringResource(R.string.audit_chain_binding, it) },
    entry.argsDigest?.let { stringResource(R.string.audit_chain_digest, it.take(10)) },
    if (entry.untrusted == true) stringResource(R.string.audit_chain_untrusted) else null,
    if (entry.unrestricted == true) stringResource(R.string.audit_chain_unrestricted) else null,
    if (entry.fullCapability == true) stringResource(R.string.audit_chain_full) else null,
    entry.contentSource?.let { stringResource(R.string.audit_chain_content_source, it) },
).joinToString(" · ")

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AuditChainCard(
    chain: AuditChain,
    onInspect: ((String) -> Unit)? = null,
    onOpenSession: ((String, Long) -> Unit)? = null,
    showSession: Boolean = false,
    showDate: Boolean = false,
) {
    val c = Dsh.colors
    val state = chain.state
    val accent = when (state) {
        AuditChainState.Rejected, AuditChainState.ExecutionFailed -> c.error
        AuditChainState.Executed, AuditChainState.Allowed -> c.success
        AuditChainState.Warning -> c.warn
        AuditChainState.Pending -> c.labelTertiary
    }
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(accent))
                Text(chain.tool.ifBlank { "tool" }, style = DshType.s14m, color = c.labelPrimary,
                    modifier = Modifier.weight(1f))
                Tag(stateLabel(state), tone = stateTone(state))
            }
            val callId = chain.callId
            val callLabel = if (callId != null) stringResource(R.string.audit_chain_call, callId.takeLast(10)) else null
            val sessionId = chain.sessionId
            val sessionLabel = if (showSession && sessionId.isNotBlank())
                stringResource(R.string.audit_chain_session, sessionId.takeLast(8)) else null
            val provenance = listOfNotNull(callLabel, sessionLabel).joinToString(" · ")
            if (provenance.isNotBlank()) {
                Text(provenance, style = DshType.mono11, color = c.labelTertiary)
            }
            if (chain.gaps.isNotEmpty()) {
                var gapText = ""
                for (kind in chain.gaps) {
                    if (gapText.isNotEmpty()) gapText += " · "
                    gapText += gapLabel(kind)
                }
                Text(stringResource(R.string.audit_chain_gaps, chain.gaps.size) + " · " + gapText,
                    style = DshType.xs13, color = c.warn)
            }
            chain.entries.forEach { entry -> AuditStep(entry, showDate) }
            if (chain.callId == null && onInspect != null) {
                Text(stringResource(R.string.audit_chain_no_call), style = DshType.xxxs11, color = c.labelTertiary)
            }
            if ((onInspect != null && callId != null) || (onOpenSession != null && chain.sessionId.isNotBlank())) {
                FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (onInspect != null && callId != null) {
                        FilterPill(stringResource(R.string.audit_chain_inspect), false) { onInspect(callId) }
                    }
                    if (onOpenSession != null && chain.sessionId.isNotBlank()) {
                        FilterPill(stringResource(R.string.audit_chain_open_session), false) { onOpenSession(chain.sessionId, chain.time) }
                    }
                }
            }
        }
    }
}

@Composable
private fun AuditStep(entry: AuditEntry, showDate: Boolean) {
    val c = Dsh.colors
    val execute = entry.stage == ApprovalAudit.STAGE_EXECUTE
    val tone = when (entry.result) {
        ApprovalAudit.RESULT_REJECTED, ApprovalAudit.EXEC_ERROR, ApprovalAudit.EXEC_DENIED -> Tone.Error
        ApprovalAudit.RESULT_ALLOWED_ONCE, ApprovalAudit.RESULT_ALLOW_SESSION, ApprovalAudit.RESULT_ALLOW_INTENT, ApprovalAudit.EXEC_OK -> Tone.Success
        else -> Tone.Neutral
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.padding(top = 5.dp).size(6.dp).clip(CircleShape)
            .background(if (execute) c.labelTertiary else c.brandPrimary))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(if (execute) stringResource(R.string.audit_chain_execution) else stringResource(R.string.audit_chain_approval),
                    style = DshType.xxs12, color = c.labelSecondary, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
                Tag(if (execute) execLabel(entry.result) else resultLabel(entry.result), tone = tone)
                Spacer(Modifier.weight(1f))
                Text(if (showDate) Fmt.dateTime(entry.time) else Fmt.clock(entry.time),
                    style = DshType.mono11, color = c.labelTertiary)
            }
            val detail = entryDetails(entry)
            if (detail.isNotBlank()) {
                Text(detail, style = DshType.xxxs11, color = c.labelTertiary)
            }
        }
    }
}
