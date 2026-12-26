package io.github.jackwener.dsh.feature.automation

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.FilterPill
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.model.Condition
import io.github.jackwener.dsh.core.model.RuleAction
import io.github.jackwener.dsh.core.model.RuleSpec
import io.github.jackwener.dsh.core.model.Step
import io.github.jackwener.dsh.core.model.Trigger
import kotlinx.serialization.json.JsonObject

/**
 * Declarative editor over [RuleSpec]. No navigation, no persistence, no duplicate validation:
 * reusable by manual rule editing, preset import, shadow dry-run and any future generative UI.
 */
@Composable
fun RuleSpecForm(
    spec: RuleSpec,
    onChange: (RuleSpec) -> Unit,
    preview: (RuleSpec) -> RulePreview,
    showPresets: Boolean,
    zh: Boolean,
) {
    val c = Dsh.colors
    var previewing by remember { mutableStateOf(false) }
    val check = preview(spec)

    if (showPresets) {
        SettingsGroupTitle(stringResource(R.string.rule_presets))
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            RulePresets.all.forEach { p ->
                FilterPill(if (zh) p.titleZh else p.titleEn, spec.name == p.spec.name) { onChange(p.spec) }
            }
        }
    }
    SettingsGroupTitle(stringResource(R.string.rule_name))
    SettingsCard {
        DInput(spec.name, { onChange(spec.copy(name = it)) }, modifier = Modifier.padding(16.dp),
            placeholder = stringResource(R.string.rule_name_hint))
    }

    SettingsGroupTitle(stringResource(R.string.rule_when))
    SettingsCard {
        val kind = RulePresets.kindOf(spec.trigger)
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RulePresets.Kind.entries.forEach { k ->
                    FilterPill(k.label(zh), kind == k) { onChange(spec.copy(trigger = k.defaultTrigger())) }
                }
            }
            Spacer(Modifier.height(2.dp))
            TriggerFields(kind, spec.trigger, zh) { onChange(spec.copy(trigger = it)) }
        }
    }

    SettingsGroupTitle(stringResource(R.string.rule_conditions))
    SettingsCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ConditionFields(spec.conditions, zh) { onChange(spec.copy(conditions = it)) }
        }
    }

    SettingsGroupTitle(stringResource(R.string.rule_then))
    SettingsCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterPill(stringResource(R.string.rule_agent_run), spec.action is RuleAction.Agent) {
                    onChange(spec.copy(action = RuleAction.Agent(if (spec.action is RuleAction.Agent) spec.action.prompt else "")))
                }
                FilterPill(stringResource(R.string.rule_fixed_steps), spec.action is RuleAction.Steps) {
                    onChange(spec.copy(action = RuleAction.Steps(if (spec.action is RuleAction.Steps) spec.action.steps else emptyList())))
                }
            }
            when (val a = spec.action) {
                is RuleAction.Agent -> DInput(a.prompt, { onChange(spec.copy(action = a.copy(prompt = it))) },
                    minHeight = 96.dp, placeholder = stringResource(R.string.rule_prompt_hint))
                is RuleAction.Steps -> StepsFields(a.steps, zh) { onChange(spec.copy(action = a.copy(steps = it))) }
            }
        }
    }

    SettingsGroupTitle(stringResource(R.string.rule_allowed_tools))
    SettingsCard {
        DInput(spec.allowedTools.joinToString(", "),
            { v -> onChange(spec.copy(allowedTools = v.split(',').map { it.trim() }.filter { it.isNotEmpty() })) },
            modifier = Modifier.padding(16.dp), placeholder = stringResource(R.string.rule_allowed_tools_hint))
    }

    RuleLimits(spec, onChange)
    SettingsGroupTitle(stringResource(R.string.rule_observe_title))
    SettingsCard {
        SettingsRow(stringResource(R.string.rule_observe_title), stringResource(R.string.rule_observe_desc),
            divider = false, onClick = { onChange(spec.copy(observe = !spec.observe)) },
            trailing = { DSwitch(spec.observe, { onChange(spec.copy(observe = it)) }) })
    }

    if (check.problems.isNotEmpty()) {
        SettingsGroupTitle(stringResource(R.string.rule_needs_fix))
        SettingsCard {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                check.problems.forEach { Text("• $it", style = DshType.xs13, color = c.error) }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    DButton(stringResource(R.string.rule_preview), { previewing = true }, variant = BtnVariant.Outline, size = BtnSize.Sm)
    Spacer(Modifier.height(24.dp))

    if (previewing) {
        val ctx = LocalContext.current
        val s = check.spec
        DDialog({ previewing = false }, stringResource(R.string.rule_preview_title), buttons = {
            DButton(stringResource(R.string.close), { previewing = false }, variant = BtnVariant.Outline)
            if (s != null) DButton(stringResource(R.string.save), { previewing = false; onChange(s) })
        }) {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(stringResource(R.string.rule_preview_note), style = DshType.xs13, color = c.labelTertiary)
                if (s != null) {
                    Text("${describeTrigger(s.trigger, zh)}", style = DshType.s14m, color = c.labelPrimary)
                    s.conditions.forEach { Text("· ${describeCondition(it, zh)}", style = DshType.xs13, color = c.labelSecondary) }
                    Text(when (val a = s.action) {
                        is RuleAction.Agent -> a.prompt
                        is RuleAction.Steps -> a.steps.joinToString(" → ") { "${it.tool} ${it.args}" }
                    }, style = DshType.xs13, color = c.labelSecondary)
                    Text(stringResource(R.string.rule_allowed_tools) + ": " + s.allowedTools.joinToString(", "), style = DshType.xxs12, color = c.labelTertiary)
                    val impactful = check.impact.tools.filter { it.risk != io.github.jackwener.dsh.core.model.Risk.read || it.outward || it.alwaysAsks }
                    if (impactful.isNotEmpty()) {
                        Text(stringResource(R.string.rule_impact_title), style = DshType.xs13m, color = c.warnLabel)
                        impactful.forEach { t ->
                            val flags = buildList {
                                when (t.risk) {
                                    io.github.jackwener.dsh.core.model.Risk.dangerous -> add(ctx.getString(R.string.risk_dangerous))
                                    io.github.jackwener.dsh.core.model.Risk.sensitive -> add(ctx.getString(R.string.risk_sensitive))
                                    io.github.jackwener.dsh.core.model.Risk.write -> add(ctx.getString(R.string.rule_impact_write))
                                    else -> Unit
                                }
                                if (t.outward) add(ctx.getString(R.string.rule_impact_external))
                                if (t.alwaysAsks) add(ctx.getString(R.string.rule_impact_always_asks))
                            }
                            val scope = t.scopes.takeIf { it.isNotEmpty() }?.joinToString(", ")?.let { " ($it)" }.orEmpty()
                            Text("• ${t.name}$scope: ${flags.joinToString(" · ")}", style = DshType.xxs12, color = c.warnLabel)
                        }
                    }
                }
                check.problems.forEach { Text("• $it", style = DshType.xs13, color = c.error) }
                check.missing.forEach { Text("• ${ctx.getString(R.string.rule_missing_prereq, it)}", style = DshType.xs13, color = c.warnLabel) }
                check.caveats.forEach { Text("• $it", style = DshType.xs13, color = c.warnLabel) }
                check.conflicts.forEach {
                    Text("• ${ctx.getString(R.string.rule_conflict_warning, it.name)}", style = DshType.xs13, color = c.warnLabel)
                }
            }
        }
    }
}

@Composable
private fun NumInput(value: String, label: String, onValue: (String) -> Unit) {
    DInput(value, { onValue(it.filter(Char::isDigit).take(6)) }, keyboardType = KeyboardType.Number, placeholder = label)
}

@Composable
private fun BoolPills(on: Boolean, yes: String, no: String, onChange: (Boolean) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterPill(yes, on) { onChange(true) }
        FilterPill(no, !on) { onChange(false) }
    }
}

private fun RulePresets.Kind.label(zh: Boolean) = when (this) {
    RulePresets.Kind.TimeAt -> if (zh) "每天定时" else "Daily at"
    RulePresets.Kind.EveryMinutes -> if (zh) "每隔" else "Every min"
    RulePresets.Kind.Wifi -> "Wi‑Fi"
    RulePresets.Kind.Bluetooth -> if (zh) "蓝牙" else "Bluetooth"
    RulePresets.Kind.Power -> if (zh) "充电" else "Power"
    RulePresets.Kind.BatteryLow -> if (zh) "低电量" else "Battery low"
    RulePresets.Kind.Headset -> if (zh) "耳机" else "Headset"
    RulePresets.Kind.Screen -> if (zh) "屏幕" else "Screen"
    RulePresets.Kind.Notification -> if (zh) "通知" else "Notification"
    RulePresets.Kind.AppOpened -> if (zh) "打开应用" else "App opened"
    RulePresets.Kind.Geofence -> if (zh) "地点" else "Place"
}

private fun RulePresets.Kind.defaultTrigger(): Trigger = when (this) {
    RulePresets.Kind.TimeAt -> Trigger.Time(at = "08:30")
    RulePresets.Kind.EveryMinutes -> Trigger.Time(everyMinutes = 60)
    RulePresets.Kind.Wifi -> Trigger.Wifi(true)
    RulePresets.Kind.Bluetooth -> Trigger.Bluetooth(true)
    RulePresets.Kind.Power -> Trigger.Power(true)
    RulePresets.Kind.BatteryLow -> Trigger.BatteryLow(15)
    RulePresets.Kind.Headset -> Trigger.Headset(true)
    RulePresets.Kind.Screen -> Trigger.Screen("unlock")
    RulePresets.Kind.Notification -> Trigger.Notification(null, null)
    RulePresets.Kind.AppOpened -> Trigger.AppOpened("")
    RulePresets.Kind.Geofence -> Trigger.Geofence(0.0, 0.0)
}

@Composable
private fun TriggerFields(kind: RulePresets.Kind, trigger: Trigger, zh: Boolean, onChange: (Trigger) -> Unit) {
    fun boolZh(v: Boolean) = if (zh) (if (v) "是" else "否") else if (v) "Yes" else "No"
    fun num(s: String?, fallback: Int) = s?.toIntOrNull() ?: fallback
    when (kind) {
        RulePresets.Kind.TimeAt -> {
            val t = trigger as? Trigger.Time ?: Trigger.Time(at = "08:30")
            DInput(t.at ?: "", { onChange(t.copy(at = it, everyMinutes = null, onceAtEpochMs = null)) }, placeholder = "HH:mm")
            DayPills(t.days, zh) { onChange(t.copy(days = it)) }
        }
        RulePresets.Kind.EveryMinutes -> {
            val t = trigger as? Trigger.Time ?: Trigger.Time(everyMinutes = 60)
            NumInput(t.everyMinutes?.toString() ?: "", if (zh) "分钟" else "Minutes") {
                onChange(t.copy(everyMinutes = it.toIntOrNull(), at = null, onceAtEpochMs = null, days = emptyList()))
            }
        }
        RulePresets.Kind.Wifi -> {
            val t = trigger as? Trigger.Wifi ?: Trigger.Wifi(true)
            BoolPills(t.connected, if (zh) "连上" else "Connected", if (zh) "断开" else "Disconnected") { onChange(t.copy(connected = it)) }
            DInput(t.ssid ?: "", { onChange(t.copy(ssid = it.ifBlank { null })) }, placeholder = if (zh) "SSID（可选）" else "SSID (optional)")
        }
        RulePresets.Kind.Bluetooth -> {
            val t = trigger as? Trigger.Bluetooth ?: Trigger.Bluetooth(true)
            BoolPills(t.connected, if (zh) "连上" else "Connected", if (zh) "断开" else "Disconnected") { onChange(t.copy(connected = it)) }
            DInput(t.deviceName ?: "", { onChange(t.copy(deviceName = it.ifBlank { null })) }, placeholder = if (zh) "设备名（可选）" else "Device (optional)")
        }
        RulePresets.Kind.Power -> {
            val t = trigger as? Trigger.Power ?: Trigger.Power(true)
            BoolPills(t.connected, if (zh) "开始充电" else "Connected", if (zh) "拔掉充电器" else "Removed") { onChange(t.copy(connected = it)) }
        }
        RulePresets.Kind.BatteryLow -> {
            val t = trigger as? Trigger.BatteryLow ?: Trigger.BatteryLow(15)
            NumInput(t.percent.toString(), if (zh) "百分比 1–99" else "Percent 1–99") { onChange(t.copy(percent = num(it, 15))) }
        }
        RulePresets.Kind.Headset -> {
            val t = trigger as? Trigger.Headset ?: Trigger.Headset(true)
            BoolPills(t.plugged, if (zh) "插入" else "Plugged", if (zh) "拔出" else "Unplugged") { onChange(t.copy(plugged = it)) }
        }
        RulePresets.Kind.Screen -> {
            val t = trigger as? Trigger.Screen ?: Trigger.Screen("unlock")
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("on" to (if (zh) "点亮" else "On"), "off" to (if (zh) "熄灭" else "Off"), "unlock" to (if (zh) "解锁" else "Unlock")).forEach { (v, l) ->
                    FilterPill(l, t.event == v) { onChange(t.copy(event = v)) }
                }
            }
        }
        RulePresets.Kind.Notification -> {
            val t = trigger as? Trigger.Notification ?: Trigger.Notification(null, null)
            DInput(t.packageName ?: "", { onChange(t.copy(packageName = it.ifBlank { null })) }, placeholder = if (zh) "包名（可选）" else "Package (optional)")
            DInput(t.keyword ?: "", { onChange(t.copy(keyword = it.ifBlank { null })) }, placeholder = if (zh) "关键词（可选）" else "Keyword (optional)")
        }
        RulePresets.Kind.AppOpened -> {
            val t = trigger as? Trigger.AppOpened ?: Trigger.AppOpened("")
            DInput(t.packageName, { onChange(t.copy(packageName = it)) }, placeholder = if (zh) "包名，如 com.tencent.mm" else "Package, e.g. com.tencent.mm")
        }
        RulePresets.Kind.Geofence -> {
            val t = trigger as? Trigger.Geofence ?: Trigger.Geofence(0.0, 0.0)
            BoolPills(t.enter, if (zh) "到达" else "Enter", if (zh) "离开" else "Leave") { onChange(t.copy(enter = it)) }
            fun dec(s: String, fallback: Double) = s.toDoubleOrNull() ?: fallback
            DInput(t.lat.toString(), { onChange(t.copy(lat = dec(it, t.lat))) }, keyboardType = KeyboardType.Decimal, placeholder = "Latitude")
            DInput(t.lng.toString(), { onChange(t.copy(lng = dec(it, t.lng))) }, keyboardType = KeyboardType.Decimal, placeholder = "Longitude")
            NumInput(t.radiusM.toInt().toString(), if (zh) "半径（米）" else "Radius (m)") { onChange(t.copy(radiusM = num(it, 200).toFloat())) }
        }
    }
}

@Composable
private fun DayPills(days: List<Int>, zh: Boolean, onChange: (List<Int>) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        (1..7).forEach { d ->
            val label = if (zh) "一二三四五六日"[d - 1].toString() else java.time.DayOfWeek.of(d).getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.ENGLISH)
            FilterPill(label, d in days) { onChange(if (d in days) days - d else (days + d).sorted()) }
        }
    }
}

@Composable
private fun ConditionFields(conditions: List<Condition>, zh: Boolean, onChange: (List<Condition>) -> Unit) {
    fun <T : Condition> toggle(c: T, factory: () -> T) =
        onChange(if (conditions.any { it::class == c::class }) conditions.filterNot { it::class == c::class } else conditions + factory())

    fun update(transform: (Condition) -> Condition) = onChange(conditions.map(transform))
    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        FilterPill(if (zh) "时段" else "Time range", conditions.any { it is Condition.TimeRange }) {
            toggle(Condition.TimeRange("08:00", "18:00")) { Condition.TimeRange("08:00", "18:00") }
        }
        FilterPill(if (zh) "星期" else "Days", conditions.any { it is Condition.Days }) {
            toggle(Condition.Days(listOf(1, 2, 3, 4, 5))) { Condition.Days(listOf(1, 2, 3, 4, 5)) }
        }
        FilterPill(if (zh) "电量区间" else "Battery", conditions.any { it is Condition.Battery }) {
            toggle(Condition.Battery(20, null)) { Condition.Battery(20, null) }
        }
        FilterPill(if (zh) "充电状态" else "Charging", conditions.any { it is Condition.Charging }) {
            toggle(Condition.Charging(true)) { Condition.Charging(true) }
        }
    }
    conditions.forEach { c ->
        when (c) {
            is Condition.TimeRange -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                DInput(c.from, { v -> update { if (it is Condition.TimeRange) it.copy(from = v) else it } }, modifier = Modifier.weight(1f), placeholder = "08:00")
                DInput(c.to, { v -> update { if (it is Condition.TimeRange) it.copy(to = v) else it } }, modifier = Modifier.weight(1f), placeholder = "18:00")
            }
            is Condition.Days -> DayPills(c.days, zh) { v -> update { if (it is Condition.Days) it.copy(days = v) else it } }
            is Condition.Battery -> Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                NumInput(c.min?.toString() ?: "", if (zh) "最低 %" else "Min %") { v -> update { if (it is Condition.Battery) it.copy(min = v.toIntOrNull()) else it } }
                NumInput(c.max?.toString() ?: "", if (zh) "最高 %" else "Max %") { v -> update { if (it is Condition.Battery) it.copy(max = v.toIntOrNull()) else it } }
            }
            is Condition.Charging -> BoolPills(c.charging, if (zh) "充电中" else "Charging", if (zh) "未充电" else "Not charging") { v ->
                update { if (it is Condition.Charging) it.copy(charging = v) else it }
            }
        }
    }
}

@Composable
private fun StepsFields(steps: List<Step>, zh: Boolean, onChange: (List<Step>) -> Unit) {
    steps.forEachIndexed { i, st ->
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            DInput(st.tool, { v -> onChange(steps.mapIndexed { j, s -> if (j == i) s.copy(tool = v) else s }) },
                modifier = Modifier.weight(1f), placeholder = if (zh) "工具名" else "Tool name")
            DInput(st.args.toString(), { v ->
                val parsed = runCatching { io.github.jackwener.dsh.core.engine.RpcJson.parseToJsonElement(v) as? JsonObject }
                    .getOrNull() ?: JsonObject(emptyMap())
                onChange(steps.mapIndexed { j, s -> if (j == i) s.copy(args = parsed) else s })
            }, modifier = Modifier.weight(1.2f), placeholder = "{}")
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        DButton(if (zh) "添加步骤" else "Add step", { onChange(steps + Step("")) }, size = BtnSize.Sm, variant = BtnVariant.Outline)
        if (steps.isNotEmpty()) DButton(if (zh) "移除末步" else "Remove last", { onChange(steps.dropLast(1)) }, size = BtnSize.Sm, variant = BtnVariant.Outline)
    }
}
