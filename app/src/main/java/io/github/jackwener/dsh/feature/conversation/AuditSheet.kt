package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.DshSheet
import io.github.jackwener.dsh.core.designsystem.FilterPill
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.session.ApprovalAudit
import io.github.jackwener.dsh.core.session.ApprovalReconciler
import io.github.jackwener.dsh.core.session.AuditEntry

/**
 * M4/A-2: read-only view of the session's local approval ledger.
 *
 * The ledger is append-only on-device evidence (ApprovalAudit); it never carries call arguments or
 * the model's reason, so nothing sensitive is re-exposed here. New [scope]/[result] values from a
 * future authorization surface (SAF, execution-point verdicts) fall back to the raw value instead
 * of needing a code change — the sheet stays honest about what was recorded.
 */
internal enum class AuditFilter { All, Allowed, Rejected, Execution }

/** Pure filter over the local ledger; kept out of the composable so it can be unit-tested. */
internal fun filterAudit(audit: List<AuditEntry>, filter: AuditFilter): List<AuditEntry> = when (filter) {
    AuditFilter.All -> audit
    AuditFilter.Allowed -> audit.filter { it.result == ApprovalAudit.RESULT_ALLOWED_ONCE || it.result == ApprovalAudit.RESULT_ALLOW_SESSION }
    AuditFilter.Rejected -> audit.filter { it.result == ApprovalAudit.RESULT_REJECTED }
    AuditFilter.Execution -> audit.filter { it.stage == ApprovalAudit.STAGE_EXECUTE }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AuditFilterRow(filter: AuditFilter, onSelect: (AuditFilter) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterPill(stringResource(R.string.audit_filter_all), filter == AuditFilter.All) { onSelect(AuditFilter.All) }
        FilterPill(stringResource(R.string.audit_filter_allowed), filter == AuditFilter.Allowed) { onSelect(AuditFilter.Allowed) }
        FilterPill(stringResource(R.string.audit_filter_rejected), filter == AuditFilter.Rejected) { onSelect(AuditFilter.Rejected) }
        FilterPill(stringResource(R.string.audit_filter_execution), filter == AuditFilter.Execution) { onSelect(AuditFilter.Execution) }
    }
}

@Composable
fun AuditSheet(audit: List<AuditEntry>, onDismiss: () -> Unit) {
    val c = Dsh.colors
    DshSheet(onDismiss, title = stringResource(R.string.audit_sheet_title)) {
        var filter by remember { mutableStateOf(AuditFilter.All) }
        AuditFilterRow(filter) { filter = it }
        val gaps = remember(audit) { ApprovalReconciler.reconcile(audit) }
        if (audit.isNotEmpty()) {
            if (gaps.isEmpty()) {
                Text(stringResource(R.string.audit_reconcile_ok), style = DshType.xs13, color = c.labelTertiary)
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(stringResource(R.string.audit_reconcile_gaps, gaps.size),
                        style = DshType.xs13, color = c.warn)
                    gaps.take(5).forEach { gap ->
                        Text(
                            stringResource(R.string.audit_reconcile_gap, gapLabel(gap.kind), gap.tool),
                            style = DshType.xs13, color = c.warn,
                        )
                    }
                    if (gaps.size > 5) {
                        Text(stringResource(R.string.audit_reconcile_more, gaps.size - 5),
                            style = DshType.xs13, color = c.labelTertiary)
                    }
                }
            }
        }
        val shown = remember(audit, filter) { filterAudit(audit, filter) }
        val listState = rememberLazyListState()
        var priorSize by remember(filter) { mutableStateOf(shown.size) }
        LaunchedEffect(filter) { if (shown.isNotEmpty()) listState.scrollToItem(0) }
        LaunchedEffect(shown.size) {
            // 新记录追加到账本末尾，反转视图把它插到顶部；按可见项索引补偿，
            // 避免审计记录持续写入时整块内容向上抖动。
            val added = shown.size - priorSize
            if (added > 0 && listState.firstVisibleItemIndex > 0) {
                listState.scrollToItem(listState.firstVisibleItemIndex + added, listState.firstVisibleItemScrollOffset)
            }
            priorSize = shown.size
        }
        if (shown.isEmpty()) {
            Text(stringResource(if (audit.isEmpty()) R.string.audit_empty else R.string.audit_filter_empty),
                style = DshType.xs13, color = c.labelTertiary)
        } else {
            LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shown.asReversed(), key = { it.key }) { entry -> AuditRow(entry) }
            }
        }
    }
}

@Composable
private fun resultLabel(result: String): String = when (result) {
    ApprovalAudit.RESULT_ALLOWED_ONCE -> stringResource(R.string.audit_result_allowed_once)
    ApprovalAudit.RESULT_ALLOW_SESSION -> stringResource(R.string.audit_result_allow_session)
    ApprovalAudit.RESULT_REJECTED -> stringResource(R.string.audit_result_rejected)
    else -> result
}

@Composable
private fun scopeLabel(scope: String): String = when (scope) {
    ApprovalAudit.SCOPE_UNATTENDED -> stringResource(R.string.audit_scope_unattended)
    ApprovalAudit.SCOPE_PRESET -> stringResource(R.string.audit_scope_preset)
    ApprovalAudit.SCOPE_SESSION_GRANT -> stringResource(R.string.audit_scope_session_grant)
    ApprovalAudit.SCOPE_CARD -> stringResource(R.string.audit_scope_card)
    ApprovalAudit.SCOPE_EXECUTION -> stringResource(R.string.audit_scope_execution)
    else -> scope
}

@Composable
private fun gapLabel(kind: ApprovalReconciler.Kind): String = stringResource(when (kind) {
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
private fun execLabel(result: String): String = when (result) {
    ApprovalAudit.EXEC_OK -> stringResource(R.string.audit_exec_ok)
    ApprovalAudit.EXEC_ERROR -> stringResource(R.string.audit_exec_error)
    ApprovalAudit.EXEC_DENIED -> stringResource(R.string.audit_exec_denied)
    else -> result
}

@Composable
private fun sourceLabel(source: String): String = when (source) {
    ApprovalAudit.SOURCE_ENGINE -> stringResource(R.string.audit_source_engine)
    ApprovalAudit.SOURCE_RULE_AGENT -> stringResource(R.string.audit_source_rule_agent)
    ApprovalAudit.SOURCE_RULE_STEPS -> stringResource(R.string.audit_source_rule_steps)
    else -> source
}

@Composable
private fun rejectReasonLabel(code: String): String = when (code) {
    "not_needed" -> stringResource(R.string.reject_reason_not_needed)
    "too_risky" -> stringResource(R.string.reject_reason_risky)
    "wrong_arguments" -> stringResource(R.string.reject_reason_wrong)
    else -> code
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AuditRow(entry: AuditEntry) {
    val c = Dsh.colors
    // 执行点记录（stage=execute）的结果是 ok/error/denied，和审批结果的 allowed-once 等分属两套词表。
    val execute = entry.stage == ApprovalAudit.STAGE_EXECUTE
    val resultTone = when (entry.result) {
        ApprovalAudit.RESULT_REJECTED, ApprovalAudit.EXEC_ERROR, ApprovalAudit.EXEC_DENIED -> Tone.Error
        ApprovalAudit.RESULT_ALLOWED_ONCE, ApprovalAudit.RESULT_ALLOW_SESSION, ApprovalAudit.EXEC_OK -> Tone.Success
        else -> Tone.Neutral
    }
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(entry.tool, style = DshType.s14m, color = c.labelPrimary, modifier = Modifier.weight(1f))
                Tag(if (execute) execLabel(entry.result) else resultLabel(entry.result), tone = resultTone)
            }
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Tag(scopeLabel(entry.scope))
                Tag(if (entry.ruleId != null) "rule #${entry.ruleId}" else stringResource(R.string.audit_preset, entry.preset))
                entry.source?.let { Tag(sourceLabel(it)) }
                entry.risk?.let { Tag(stringResource(R.string.audit_risk, it), tone = Tone.Warn) }
                if (entry.outward == true) Tag(stringResource(R.string.audit_outward), tone = Tone.Warn)
                entry.rejectReason?.let { Tag(stringResource(R.string.audit_reject_reason, rejectReasonLabel(it))) }
            }
            Text(Fmt.clock(entry.time), style = DshType.mono11, color = c.labelTertiary)
        }
    }
}
