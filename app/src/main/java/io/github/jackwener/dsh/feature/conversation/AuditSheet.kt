package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshSheet
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.FilterPill
import io.github.jackwener.dsh.core.session.ApprovalAudit
import io.github.jackwener.dsh.core.session.AuditEntry
import io.github.jackwener.dsh.feature.audit.AuditChainCard
import io.github.jackwener.dsh.feature.audit.AuditChain
import io.github.jackwener.dsh.feature.audit.auditChains

/**
 * M4/A-2: read-only view of the session's local approval ledger.
 *
 * Approvals and execution records are paired into provenance chains by callId. The ledger is
 * append-only on-device evidence (ApprovalAudit); it never carries call arguments or the model's
 * reason, so nothing sensitive is re-exposed here. Clicking “查看轨迹” jumps to the matching tool
 * record in this session's trajectory; records without a callId stay standalone.
 */
internal enum class AuditFilter { All, Allowed, Rejected, Execution }

/** Pure filter over the local ledger; kept out of the composable so it can be unit-tested. */
internal fun filterAudit(audit: List<AuditEntry>, filter: AuditFilter): List<AuditEntry> = when (filter) {
    AuditFilter.All -> audit
    AuditFilter.Allowed -> audit.filter { it.result == ApprovalAudit.RESULT_ALLOWED_ONCE || it.result == ApprovalAudit.RESULT_ALLOW_SESSION || it.result == ApprovalAudit.RESULT_ALLOW_INTENT }
    AuditFilter.Rejected -> audit.filter { it.result == ApprovalAudit.RESULT_REJECTED }
    AuditFilter.Execution -> audit.filter { it.stage == ApprovalAudit.STAGE_EXECUTE }
}

/**
 * Chain-preserving audit query: chains are always built and reconciled from the full ledger first,
 * then filtered as a whole (approval → execution → gaps). Filtering raw entries before grouping
 * would fabricate MISSING_APPROVAL / APPROVED_NOT_EXECUTED gaps for chains that are in fact intact.
 */
internal data class AuditQuery(
    val result: AuditFilter = AuditFilter.All,
    val risk: String? = null,
    val outwardOnly: Boolean = false,
    val source: String? = null,
    val gapsOnly: Boolean = false,
) {
    val hasEntryFilter: Boolean get() = result != AuditFilter.All || risk != null || outwardOnly || source != null

    fun matches(entry: AuditEntry): Boolean =
        when (result) {
            AuditFilter.All -> true
            AuditFilter.Allowed -> entry.result == ApprovalAudit.RESULT_ALLOWED_ONCE || entry.result == ApprovalAudit.RESULT_ALLOW_SESSION || entry.result == ApprovalAudit.RESULT_ALLOW_INTENT
            AuditFilter.Rejected -> entry.result == ApprovalAudit.RESULT_REJECTED
            AuditFilter.Execution -> entry.stage == ApprovalAudit.STAGE_EXECUTE
        } &&
            (risk == null || entry.risk == risk) &&
            (!outwardOnly || entry.outward == true) &&
            (source == null || (entry.source ?: ApprovalAudit.SOURCE_ENGINE) == source)
}

internal fun filterAuditChains(chains: List<AuditChain>, query: AuditQuery): List<AuditChain> = chains.filter { chain ->
    (!query.hasEntryFilter || chain.entries.any { query.matches(it) }) &&
        (!query.gapsOnly || chain.gaps.isNotEmpty())
}

@Composable
private fun AuditFilterRow(query: AuditQuery, onSelect: (AuditQuery) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterPill(stringResource(R.string.audit_filter_all), query.result == AuditFilter.All) { onSelect(query.copy(result = AuditFilter.All)) }
        FilterPill(stringResource(R.string.audit_filter_allowed), query.result == AuditFilter.Allowed) { onSelect(query.copy(result = AuditFilter.Allowed)) }
        FilterPill(stringResource(R.string.audit_filter_rejected), query.result == AuditFilter.Rejected) { onSelect(query.copy(result = AuditFilter.Rejected)) }
        FilterPill(stringResource(R.string.audit_filter_execution), query.result == AuditFilter.Execution) { onSelect(query.copy(result = AuditFilter.Execution)) }
    }
}

@Composable
private fun AuditDimensionRow(query: AuditQuery, onSelect: (AuditQuery) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterPill(stringResource(R.string.audit_risk_all), query.risk == null) { onSelect(query.copy(risk = null)) }
        listOf(
            "read" to R.string.audit_risk_read,
            "sensitive" to R.string.audit_risk_sensitive,
            "write" to R.string.audit_risk_write,
            "dangerous" to R.string.audit_risk_dangerous,
        ).forEach { (value, label) ->
            FilterPill(stringResource(label), query.risk == value) { onSelect(query.copy(risk = value)) }
        }
        FilterPill(stringResource(R.string.audit_outward_only), query.outwardOnly) { onSelect(query.copy(outwardOnly = !query.outwardOnly)) }
        FilterPill(stringResource(R.string.audit_gaps_only), query.gapsOnly) { onSelect(query.copy(gapsOnly = !query.gapsOnly)) }
    }
}

@Composable
private fun AuditSourceRow(query: AuditQuery, onSelect: (AuditQuery) -> Unit) {
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterPill(stringResource(R.string.audit_source_all), query.source == null) { onSelect(query.copy(source = null)) }
        listOf(
            ApprovalAudit.SOURCE_ENGINE to R.string.audit_source_engine,
            ApprovalAudit.SOURCE_RULE_AGENT to R.string.audit_source_rule_agent,
            ApprovalAudit.SOURCE_RULE_STEPS to R.string.audit_source_rule_steps,
            ApprovalAudit.SOURCE_APP to R.string.audit_source_app,
        ).forEach { (value, label) ->
            FilterPill(stringResource(label), query.source == value) { onSelect(query.copy(source = value)) }
        }
    }
}

@Composable
fun AuditSheet(
    audit: List<AuditEntry>,
    onInspect: ((String) -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val c = Dsh.colors
    DshSheet(onDismiss, title = stringResource(R.string.audit_sheet_title)) {
        var query by remember { mutableStateOf(AuditQuery()) }
        AuditFilterRow(query) { query = it }
        AuditDimensionRow(query) { query = it }
        AuditSourceRow(query) { query = it }
        val allChains = remember(audit) { auditChains(audit) }
        val gapCount = allChains.sumOf { it.gaps.size }
        if (audit.isNotEmpty()) {
            if (gapCount == 0) {
                Text(stringResource(R.string.audit_reconcile_ok), style = DshType.xs13, color = c.labelTertiary)
            } else {
                Text(stringResource(R.string.audit_reconcile_gaps, gapCount),
                    style = DshType.xs13, color = c.warn)
            }
        }
        val chains = remember(allChains, query) { filterAuditChains(allChains, query) }
        val listState = rememberLazyListState()
        var priorSize by remember(query) { mutableStateOf(chains.size) }
        LaunchedEffect(query) { if (chains.isNotEmpty()) listState.scrollToItem(0) }
        LaunchedEffect(chains.size) {
            // 新记录追加到账本末尾，反转视图把它插到顶部；按可见项索引补偿，
            // 避免审计记录持续写入时整块内容向上抖动。
            val added = chains.size - priorSize
            if (added > 0 && listState.firstVisibleItemIndex > 0) {
                listState.scrollToItem(listState.firstVisibleItemIndex + added, listState.firstVisibleItemScrollOffset)
            }
            priorSize = chains.size
        }
        if (chains.isEmpty()) {
            Text(stringResource(if (audit.isEmpty()) R.string.audit_empty else R.string.audit_filter_empty),
                style = DshType.xs13, color = c.labelTertiary)
        } else {
            LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(chains, key = { it.key }) { chain ->
                    AuditChainCard(chain, onInspect = onInspect)
                }
            }
        }
    }
}
