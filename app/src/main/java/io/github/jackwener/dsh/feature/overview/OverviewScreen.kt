package io.github.jackwener.dsh.feature.overview

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.UsageEntity
import io.github.jackwener.dsh.core.engine.RpcJson
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.DTopBar
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.FilterPill
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.StateDot
import io.github.jackwener.dsh.core.designsystem.DotKind
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.session.AuditEntry
import io.github.jackwener.dsh.core.model.RuleSpec
import io.github.jackwener.dsh.feature.automation.describeTrigger
import io.github.jackwener.dsh.feature.audit.AuditChainCard
import io.github.jackwener.dsh.feature.audit.auditChains
import java.time.LocalDate
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.roundToInt

private enum class ActivityMetric { Tokens, Cache, Approvals, Sessions }

private data class DayUsage(
    val day: LocalDate,
    val total: Long,
    val cached: Long,
    val input: Long,
    val approvals: Int,
    val denied: Int,
    val sessions: Int,
) {
    fun value(metric: ActivityMetric): Long = when (metric) {
        ActivityMetric.Tokens -> total
        ActivityMetric.Cache -> if (input > 0) cached * 100 / input else 0
        ActivityMetric.Approvals -> approvals.toLong()
        ActivityMetric.Sessions -> sessions.toLong()
    }
}

/** 使用总览: interactive activity curve, approval donut, KPIs, rules and the global audit trail. */
@Composable
fun OverviewScreen(
    onBack: () -> Unit,
    onOpenAutomation: () -> Unit,
    onOpenRule: (Long) -> Unit,
    onOpenSession: (String, Long) -> Unit,
    onPrompt: (String) -> Unit,
    vm: OverviewViewModel = hiltViewModel(),
) {
    val c = Dsh.colors
    val zh = LocalConfiguration.current.locales[0].language == "zh"
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val rules by vm.rules.collectAsStateWithLifecycle()
    val usage by vm.usage.collectAsStateWithLifecycle()
    val audit by vm.audit.collectAsStateWithLifecycle()

    var selectedDay by remember { mutableIntStateOf(-1) }
    var selectedSlice by remember { mutableIntStateOf(-1) }
    var selectedTool by remember { mutableStateOf<String?>(null) }
    var metric by remember { mutableStateOf(ActivityMetric.Tokens) }

    val approvals = remember(audit) { approvalRows(audit) }
    val byDay = remember(usage, approvals, sessions) {
        val map = usage.associateBy { it.day }
        val approvalsByDay = approvals.groupBy { localDate(it.time) }
        val sessionsByDay = sessions.groupBy { localDate(it.createdAt) }
        (0 until 14).map { back ->
            val d = LocalDate.now().minusDays(back.toLong())
            val u = map[d.format(DateTimeFormatter.ISO_LOCAL_DATE)]
            val input = u?.inputTokens ?: 0L
            val output = u?.outputTokens ?: 0L
            val dayApprovals = approvalsByDay[d].orEmpty()
            DayUsage(
                day = d,
                total = input + output,
                cached = u?.cachedTokens ?: 0L,
                input = input,
                approvals = dayApprovals.size,
                denied = dayApprovals.count { auditGroup(it.result) == "deny" },
                sessions = sessionsByDay[d].orEmpty().size,
            )
        }.reversed()
    }
    val sliceLabels = listOf(
        stringResource(R.string.overview_allow), stringResource(R.string.overview_session),
        stringResource(R.string.overview_deny), stringResource(R.string.overview_other),
    )
    val slices = remember(approvals, sliceLabels) {
        val groups = approvals.groupBy { auditGroup(it.result) }
        listOf(
            Slice("allow", sliceLabels[0], c.success, groups["allow"].orEmpty().size),
            Slice("session", sliceLabels[1], c.info, groups["session"].orEmpty().size),
            Slice("deny", sliceLabels[2], c.error, groups["deny"].orEmpty().size),
            Slice("other", sliceLabels[3], c.amber, groups.values.flatten().size - groups["allow"].orEmpty().size - groups["session"].orEmpty().size - groups["deny"].orEmpty().size),
        )
    }
    val selectedDate = byDay.getOrNull(selectedDay)?.day
    val shownAudit = remember(audit, approvals, selectedSlice, selectedTool, selectedDate) {
        val key = slices.getOrNull(selectedSlice)?.key
        val pool = if (key == null) audit else approvals
        pool.filter {
            (key == null || auditGroup(it.result) == key) &&
                (selectedTool == null || it.tool == selectedTool) &&
                (selectedDate == null || localDate(it.time) == selectedDate)
        }
    }
    val shownSessions = remember(sessions, selectedDate) {
        if (selectedDate == null) sessions
        else sessions.filter { localDate(it.createdAt) == selectedDate || localDate(it.updatedAt) == selectedDate }
    }
    val friction = remember(approvals) { frictionByTool(approvals) }
    val todayStart = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    val digest = remember(approvals, todayStart) { dailyDigest(approvals, todayStart) }
    val suggestionLabels = OverviewSuggestionLabels(
        digestTitle = stringResource(R.string.overview_daily_summary),
        digestDetail = stringResource(R.string.overview_suggestion_digest_detail),
        digestPrompt = stringResource(R.string.overview_suggestion_digest_prompt),
        frictionTitle = stringResource(R.string.overview_suggestion_friction_title),
        frictionDetail = stringResource(R.string.overview_friction_detail),
        frictionPrompt = stringResource(R.string.overview_suggestion_friction_prompt),
    )
    val suggestions = remember(approvals, todayStart, suggestionLabels) {
        overviewSuggestions(approvals, todayStart, suggestionLabels)
    }
    val shownChains = remember(shownAudit) { auditChains(shownAudit) }
    val metricLabels = listOf(
        stringResource(R.string.overview_metric_tokens),
        stringResource(R.string.overview_metric_cache),
        stringResource(R.string.overview_metric_approvals),
        stringResource(R.string.overview_metric_sessions),
    )
    val filterParts = listOfNotNull(
        selectedDate?.format(DateTimeFormatter.ofPattern("M/d")),
        slices.getOrNull(selectedSlice)?.label,
        selectedTool,
    )

    LazyColumn(contentPadding = PaddingValues(bottom = 28.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        item {
            DTopBar(stringResource(R.string.overview_title), onBack)
            Text(stringResource(R.string.overview_subtitle), Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                style = DshType.xs13, color = c.labelTertiary)
        }
        item {
            SettingsGroupTitle(stringResource(R.string.overview_activity))
            SettingsCard {
                val idx = if (selectedDay in byDay.indices) selectedDay else byDay.lastIndex
                val day = byDay[idx]
                val dayLabel = day.day.format(DateTimeFormatter.ofPattern("M/d"))
                Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp), verticalAlignment = Alignment.Bottom) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            when (metric) {
                                ActivityMetric.Tokens -> fmtTokens(day.total)
                                ActivityMetric.Cache -> "${day.value(metric)}%"
                                ActivityMetric.Approvals -> day.approvals.toString()
                                ActivityMetric.Sessions -> day.sessions.toString()
                            },
                            style = DshType.l20, color = c.labelPrimary,
                        )
                        Text(
                            when (metric) {
                                ActivityMetric.Tokens ->
                                    stringResource(R.string.overview_day_tokens, dayLabel) + " · " +
                                        stringResource(R.string.overview_day_cached, fmtTokens(day.cached))
                                ActivityMetric.Cache ->
                                    stringResource(R.string.overview_day_tokens, dayLabel) + " · " +
                                        stringResource(R.string.overview_day_cached, fmtTokens(day.cached)) + " / " +
                                        fmtTokens(day.input)
                                ActivityMetric.Approvals ->
                                    stringResource(R.string.overview_day_approvals, dayLabel, day.approvals, day.denied)
                                ActivityMetric.Sessions -> stringResource(R.string.overview_day_sessions, dayLabel, day.sessions)
                            },
                            style = DshType.xxxs11, color = c.labelTertiary,
                        )
                    }
                    Tag(metricLabels[metric.ordinal], tone = Tone.Neutral)
                }
                Segmented(metricLabels, metric.ordinal, onSelect = { metric = ActivityMetric.entries[it] },
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp))
                Spacer(Modifier.height(10.dp))
                ActivityCurve(byDay, idx, metric, onSelect = { selectedDay = it })
                Text(stringResource(R.string.overview_activity_hint), Modifier.padding(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 10.dp),
                    style = DshType.xxxs11, color = c.labelTertiary)
                if (selectedDay in byDay.indices) {
                    Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 2.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(dayLabel, Modifier.weight(1f), style = DshType.xxs12, color = c.labelSecondary)
                        FilterPill(stringResource(R.string.overview_clear_filters), selected = false, onClick = { selectedDay = -1 })
                    }
                    Spacer(Modifier.height(8.dp))
                }
            }
        }
        item {
            SettingsGroupTitle(stringResource(R.string.overview_glance))
            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                KpiTile(stringResource(R.string.overview_sessions), sessions.size.toString(), c.brandPrimary,
                    Modifier.weight(1f), selected = metric == ActivityMetric.Sessions,
                    onClick = { metric = ActivityMetric.Sessions })
                KpiTile(stringResource(R.string.overview_rules), "${rules.count { it.enabled }}/${rules.size}", c.business,
                    Modifier.weight(1f), selected = false, onClick = onOpenAutomation)
                KpiTile(stringResource(R.string.overview_approvals), approvals.size.toString(), c.info,
                    Modifier.weight(1f), selected = metric == ActivityMetric.Approvals,
                    onClick = { metric = ActivityMetric.Approvals })
                val input = usage.sumOf { it.inputTokens }
                val cached = usage.sumOf { it.cachedTokens }
                // inputTokens includes cachedTokens (SessionStore.recordUsage), so the hit rate is cached / input.
                val hit = if (input > 0) (cached * 100 / input).coerceIn(0, 100) else 0
                KpiTile(stringResource(R.string.overview_cache), "$hit%", c.success,
                    Modifier.weight(1f), selected = metric == ActivityMetric.Cache,
                    onClick = { metric = ActivityMetric.Cache })
            }
        }
        if (suggestions.isNotEmpty()) {
            item {
                SettingsGroupTitle(stringResource(R.string.overview_suggestions))
                SettingsCard {
                    suggestions.forEachIndexed { i, s ->
                        SettingsRow(s.title, s.detail, divider = i > 0,
                            leading = { StateDot(DotKind.Info) },
                            trailing = { Tag(stringResource(R.string.overview_suggestion_readonly), tone = Tone.Info) },
                            onClick = { onPrompt(s.prompt) })
                    }
                }
            }
        }
        item {
            SettingsGroupTitle(stringResource(R.string.overview_approval_mix))
            SettingsCard {
                val approvalTotal = slices.sumOf { it.count }
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    ApprovalDonut(slices, selectedSlice, onSelect = { selectedSlice = if (selectedSlice == it) -1 else it })
                    Spacer(Modifier.width(18.dp))
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        slices.forEachIndexed { i, s ->
                            Row(Modifier.fillMaxWidth().clip(Radius.sm).clickable { selectedSlice = if (selectedSlice == i) -1 else i }
                                .padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(s.color))
                                Spacer(Modifier.width(8.dp))
                                Text(s.label, Modifier.weight(1f), style = DshType.xxs12, color = if (selectedSlice == i) c.labelPrimary else c.labelSecondary)
                                Text("${s.count} · ${if (approvalTotal > 0) s.count * 100 / approvalTotal else 0}%",
                                    style = DshType.mono12, color = c.labelPrimary, fontWeight = FontWeight.Medium)
                            }
                        }
                    }
                }
                val selectedKey = slices.getOrNull(selectedSlice)?.key
                val selectedTools = remember(approvals, selectedKey) {
                    if (selectedKey == null) emptyList()
                    else approvals.filter { auditGroup(it.result) == selectedKey }
                        .groupingBy { it.tool }.eachCount().entries
                        .sortedByDescending { it.value }.take(4)
                }
                if (selectedTools.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(stringResource(R.string.overview_slice_tools), style = DshType.xxxs11, color = c.labelTertiary)
                        selectedTools.forEach { (tool, count) ->
                            FilterPill("$tool $count", selected = selectedTool == tool,
                                onClick = { selectedTool = if (selectedTool == tool) null else tool })
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                Text(stringResource(R.string.overview_slice_hint), Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
                    style = DshType.xxxs11, color = c.labelTertiary)
            }
        }
        item {
            SettingsGroupTitle(stringResource(R.string.overview_rules))
            SettingsCard {
                val active = rules.filter { it.enabled }.take(3)
                if (active.isEmpty()) SettingsRow(stringResource(R.string.overview_no_rules), null, divider = false,
                    onClick = onOpenAutomation, trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
                else active.forEachIndexed { i, r ->
                    val spec = runCatching { RpcJson.decodeFromJsonElement(RuleSpec.serializer(), RpcJson.parseToJsonElement(r.specJson)) }.getOrNull()
                    SettingsRow(spec?.name ?: "#${r.id}",
                        spec?.let { describeTrigger(it.trigger, zh) }, divider = i > 0,
                        leading = { StateDot(DotKind.Done) },
                        trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) },
                        onClick = { onOpenRule(r.id) })
                }
            }
        }
        item {
            SettingsGroupTitle(stringResource(R.string.overview_friction) + if (selectedTool != null) " · $selectedTool" else "")
            SettingsCard {
                if (friction.isEmpty()) SettingsRow(stringResource(R.string.overview_no_audit), null, divider = false)
                else friction.forEachIndexed { i, f ->
                    SettingsRow(f.tool, stringResource(R.string.overview_friction_detail, f.total, f.denied),
                        divider = i > 0,
                        onClick = { selectedTool = if (selectedTool == f.tool) null else f.tool },
                        trailing = {
                            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Tag("${f.denied * 100 / f.total}%", tone = if (f.denied > 0) Tone.Warn else Tone.Info)
                                Box(Modifier.width(48.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(c.borderL2)) {
                                    Box(Modifier.fillMaxWidth(f.denied.toFloat() / f.total).fillMaxHeight()
                                        .background(if (f.denied > 0) c.error else c.success))
                                }
                            }
                        })
                }
                if (selectedTool != null) {
                    val toolRows = remember(approvals, selectedTool) { approvals.filter { it.tool == selectedTool } }
                    val groups = remember(toolRows) { toolRows.groupingBy { auditGroup(it.result) }.eachCount() }
                    val allow = groups["allow"] ?: 0
                    val session = groups["session"] ?: 0
                    val deny = groups["deny"] ?: 0
                    SettingsRow(
                        stringResource(R.string.overview_selected_tool, selectedTool ?: ""),
                        stringResource(R.string.overview_tool_breakdown, allow, session, deny,
                            (toolRows.size - allow - session - deny).coerceAtLeast(0)),
                        divider = true,
                        leading = { StateDot(DotKind.Info) },
                    )
                }
            }
        }
        item {
            val todayTokens = byDay.last().total
            SettingsGroupTitle(stringResource(R.string.overview_daily))
            SettingsCard {
                SettingsRow(stringResource(R.string.overview_daily_summary),
                    stringResource(R.string.overview_daily_detail, digest.first, digest.second, todayTokens),
                    divider = false)
            }
        }
        item {
            SettingsGroupTitle(stringResource(R.string.overview_audit) +
                if (filterParts.isNotEmpty()) " · ${filterParts.joinToString(" · ")}" else "")
            if (filterParts.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.overview_filter_current, filterParts.joinToString(" · ")),
                        Modifier.weight(1f), style = DshType.xxxs11, color = c.labelTertiary)
                    FilterPill(stringResource(R.string.overview_clear_filters), selected = false, onClick = {
                        selectedSlice = -1; selectedTool = null; selectedDay = -1
                    })
                }
            }
            if (shownAudit.isEmpty()) {
                SettingsCard { SettingsRow(stringResource(R.string.overview_no_audit), null, divider = false) }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    shownChains.take(8).forEach { chain ->
                        AuditChainCard(chain, onOpenSession = { sid, time -> onOpenSession(sid, time) },
                            showSession = true, showDate = true)
                    }
                }
            }
        }
        item {
            SettingsGroupTitle(stringResource(R.string.overview_recent) +
                if (selectedDate != null) " · ${selectedDate.format(DateTimeFormatter.ofPattern("M/d"))}" else "")
            SettingsCard {
                if (shownSessions.isEmpty()) SettingsRow(stringResource(R.string.overview_no_sessions), null, divider = false)
                else shownSessions.take(5).forEachIndexed { i, s ->
                    SettingsRow(s.title.ifBlank { stringResource(R.string.overview_untitled) }, null,
                        divider = i > 0, onClick = { onOpenSession(s.id, 0L) },
                        trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
                }
            }
        }
    }
}

private data class Slice(val key: String, val label: String, val color: Color, val count: Int)
internal data class Friction(val tool: String, val total: Int, val denied: Int)

/** Read-only friction ranking: which tools produce the most approvals and denials. */
internal fun frictionByTool(audit: List<AuditEntry>): List<Friction> = audit
    .filter { it.tool.isNotBlank() }
    .groupBy { it.tool }
    .map { (tool, rows) -> Friction(tool, rows.size, rows.count { auditGroup(it.result) == "deny" }) }
    .sortedWith(compareByDescending<Friction> { it.denied * 3 + it.total }.thenBy { it.tool })
    .take(6)

/** Only approval decisions feed the approval charts; execution-point records are audit history. */
internal fun approvalRows(audit: List<AuditEntry>) = audit.filter {
    it.stage == null || it.stage == io.github.jackwener.dsh.core.session.ApprovalAudit.STAGE_APPROVE
}

/** Read-only daily wrap-up: approvals, denials and token total for the current calendar day. */
internal fun dailyDigest(audit: List<AuditEntry>, dayStartMs: Long): Pair<Int, Int> {
    val rows = audit.filter { it.time >= dayStartMs }
    return rows.count { auditGroup(it.result) == "allow" || auditGroup(it.result) == "session" } to
        rows.count { auditGroup(it.result) == "deny" }
}

internal fun auditGroup(result: String) = when {
    result.equals("allowed-once", true) || result.equals("allow", true) || result.equals("approved", true) || result.equals("once", true) -> "allow"
    result.equals("allow-session", true) || result.equals("allow-intent", true) || result.equals("session", true) || result.equals("auto", true) || result.equals("whitelist", true) -> "session"
    result.equals("rejected", true) || result.equals("deny", true) || result.equals("denied", true) || result.equals("reject", true) -> "deny"
    else -> "other"
}
private fun fmtTokens(n: Long) = when {
    n >= 1_000_000 -> "%.1fM".format(n / 1_000_000.0)
    n >= 1_000 -> "%.1fK".format(n / 1_000.0)
    else -> n.toString()
}

private fun localDate(ms: Long): LocalDate =
    Instant.ofEpochMilli(ms).atZone(ZoneId.systemDefault()).toLocalDate()

/** Smooth cubic area chart; tapping or dragging any day selects it and updates the readout above. */
@Composable
private fun ActivityCurve(days: List<DayUsage>, selected: Int, metric: ActivityMetric, onSelect: (Int) -> Unit) {
    val c = Dsh.colors
    val values = days.map { it.value(metric) }
    val max = max(1L, values.maxOf { it })
    var widthPx by remember { mutableIntStateOf(0) }
    Canvas(Modifier.fillMaxWidth().height(112.dp)
        .onSizeChanged { widthPx = it.width }
        .pointerInput(days.size) {
            fun pick(x: Float) {
                if (widthPx <= 0) return
                val pad = 12.dp.toPx()
                val step = (widthPx - pad * 2) / days.lastIndex.coerceAtLeast(1)
                onSelect(((x - pad) / step).roundToInt().coerceIn(0, days.lastIndex))
            }
            awaitEachGesture {
                val down = awaitFirstDown()
                pick(down.position.x)
                drag(down.id) { change -> pick(change.position.x) }
            }
        }) {
        val pad = 12.dp.toPx()
        val step = (size.width - pad * 2) / maxOf(1, days.size - 1)
        val pts = values.mapIndexed { i, value ->
            Offset(pad + i * step, size.height - 20.dp.toPx() - (value.toFloat() / max) * (size.height - 34.dp.toPx()))
        }
        // horizontal guides
        for (g in 0..2) {
            val y = size.height - 20.dp.toPx() - g * (size.height - 34.dp.toPx()) / 2
            drawLine(c.borderL1, Offset(pad, y), Offset(size.width - pad, y), strokeWidth = 1f)
        }
        val fill = Path().apply {
            moveTo(pts.first().x, size.height - 20.dp.toPx())
            lineTo(pts.first().x, pts.first().y)
            for (i in 0 until pts.lastIndex) {
                val p0 = pts[i]; val p1 = pts[i + 1]
                val mid = (p0.x + p1.x) / 2
                cubicTo(mid, p0.y, mid, p1.y, p1.x, p1.y)
            }
            lineTo(pts.last().x, size.height - 20.dp.toPx())
            close()
        }
        val accent = when (metric) {
            ActivityMetric.Tokens -> c.brandPrimary
            ActivityMetric.Cache -> c.success
            ActivityMetric.Approvals -> c.info
            ActivityMetric.Sessions -> c.business
        }
        drawPath(fill, Brush.verticalGradient(listOf(accent.copy(alpha = 0.24f), accent.copy(alpha = 0.01f))))
        val line = Path().apply {
            moveTo(pts.first().x, pts.first().y)
            for (i in 0 until pts.lastIndex) {
                val p0 = pts[i]; val p1 = pts[i + 1]; val mid = (p0.x + p1.x) / 2
                cubicTo(mid, p0.y, mid, p1.y, p1.x, p1.y)
            }
        }
        drawPath(line, accent, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
        if (selected in pts.indices) {
            val p = pts[selected]
            drawLine(accent.copy(alpha = 0.45f), Offset(p.x, p.y), Offset(p.x, size.height - 20.dp.toPx()), strokeWidth = 1.dp.toPx())
            drawCircle(c.bgBase, radius = 6.dp.toPx(), center = p)
            drawCircle(accent, radius = 4.dp.toPx(), center = p)
        }
    }
    Row(Modifier.fillMaxWidth().padding(horizontal = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        listOf(0, days.lastIndex / 2, days.lastIndex).forEach { i ->
            Text(days[i].day.format(DateTimeFormatter.ofPattern("M/d")), style = DshType.tiny10,
                color = if (i == selected) c.labelPrimary else c.labelTertiary)
        }
    }
}

/** Interactive donut: tapping a segment (or its legend) filters the audit list. */
@Composable
private fun ApprovalDonut(slices: List<Slice>, selected: Int, onSelect: (Int) -> Unit) {
    val c = Dsh.colors
    val total = slices.sumOf { it.count }.coerceAtLeast(1)
    Box(Modifier.size(96.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(96.dp).pointerInput(slices) {
            detectTapGestures { off ->
                val cx = size.width / 2; val cy = size.height / 2
                val dx = off.x - cx; val dy = off.y - cy
                val dist = kotlin.math.sqrt(dx * dx + dy * dy)
                if (dist !in 24.dp.toPx()..48.dp.toPx()) return@detectTapGestures
                var angle = (kotlin.math.atan2(dy.toDouble(), dx.toDouble()).toFloat() * 180f / PI.toFloat()) + 90f
                if (angle < 0) angle += 360f
                var acc = 0f
                slices.forEachIndexed { i, s ->
                    if (s.count == 0) return@forEachIndexed
                    val sweep = 360f * s.count / total
                    if (angle in acc..(acc + sweep)) { onSelect(i); return@detectTapGestures }
                    acc += sweep
                }
            }
        }) {
            val stroke = 10.dp.toPx()
            val arcSize = Size(size.width - stroke, size.height - stroke)
            val topLeft = Offset(stroke / 2, stroke / 2)
            var start = -90f
            slices.forEachIndexed { i, s ->
                val sweep = 360f * s.count / total
                val alpha = if (selected == -1 || selected == i) 1f else 0.28f
                drawArc(s.color.copy(alpha = alpha), start, sweep - 2f, false,
                    topLeft, arcSize, style = Stroke(width = if (selected == i) stroke + 2.dp.toPx() else stroke))
                start += sweep
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            val active = slices.getOrNull(selected)
            Text(active?.count?.toString() ?: total.toString(), style = DshType.l20, color = c.labelPrimary)
            Text(active?.label ?: stringResource(R.string.overview_total), style = DshType.tiny10, color = c.labelTertiary)
        }
    }
}

@Composable
private fun KpiTile(label: String, value: String, accent: Color, modifier: Modifier = Modifier,
                    selected: Boolean = false, onClick: () -> Unit) {
    val c = Dsh.colors
    Column(modifier.clip(Radius.lg)
        .background(if (selected) accent.copy(alpha = 0.10f) else c.bgLayer1)
        .border(if (selected) 1.5.dp else Hairline, if (selected) accent.copy(alpha = 0.55f) else c.borderL2, Radius.lg)
        .clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 10.dp)) {
        Box(Modifier.size(18.dp).clip(RoundedCornerShape(6.dp)).background(accent.copy(alpha = 0.14f)), contentAlignment = Alignment.Center) {
            Box(Modifier.size(6.dp).clip(RoundedCornerShape(3.dp)).background(accent))
        }
        Spacer(Modifier.height(8.dp))
        Text(value, style = DshType.l20, color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(label, style = DshType.tiny10, color = c.labelTertiary)
    }
}
