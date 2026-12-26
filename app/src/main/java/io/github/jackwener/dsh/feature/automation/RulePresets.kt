package io.github.jackwener.dsh.feature.automation

import io.github.jackwener.dsh.core.model.Condition
import io.github.jackwener.dsh.core.model.RuleAction
import io.github.jackwener.dsh.core.model.RuleSpec
import io.github.jackwener.dsh.core.model.Trigger

/** Safe, read-only-first starting points. Every preset is still validated by [io.github.jackwener.dsh.core.trigger.validateRule]. */
object RulePresets {
    data class Preset(val key: String, val titleZh: String, val titleEn: String, val spec: RuleSpec)

    val all = listOf(
        Preset("briefing", "工作日早报", "Weekday briefing", RuleSpec(
            name = "工作日早报",
            trigger = Trigger.Time(at = "08:30", days = listOf(1, 2, 3, 4, 5)),
            action = RuleAction.Agent("只读汇总今天的日程和重要未读通知，输出简短简报；不发送、不删除任何内容"),
            allowedTools = listOf("notification_list", "device_status"),
            cooldownSeconds = 0, dailyLimit = 1,
        )),
        Preset("low_battery", "低电量提醒", "Low battery reminder", RuleSpec(
            name = "低电量提醒",
            trigger = Trigger.BatteryLow(15),
            conditions = listOf(Condition.Charging(false)),
            action = RuleAction.Agent("提醒我电量低于 15% 且未充电，给出省电建议；不要修改系统设置"),
            allowedTools = listOf("device_status"),
        )),
        Preset("unlock_focus", "解锁后今日第一件事", "First task after unlock", RuleSpec(
            name = "解锁后今日第一件事",
            trigger = Trigger.Screen("unlock"),
            conditions = listOf(Condition.TimeRange("07:30", "09:30")),
            action = RuleAction.Agent("只读查看今天的日程，提醒第一件事；不执行任何写操作"),
            allowedTools = listOf("device_status"),
            cooldownSeconds = 600, dailyLimit = 1,
        )),
        Preset("charging_tidy", "充电时整理建议", "Tidy suggestions while charging", RuleSpec(
            name = "充电时整理建议",
            trigger = Trigger.Power(true),
            action = RuleAction.Agent("只读列出下载目录最近文件并给出整理建议；不移动、不删除"),
            allowedTools = listOf("device_status"),
        )),
        Preset("arrive_home", "到家提醒", "Arrive home reminder", RuleSpec(
            name = "到家提醒",
            trigger = Trigger.Wifi(connected = true, ssid = null),
            action = RuleAction.Agent("只读检查待办事项并提醒到家后要做的事；不发送消息"),
            allowedTools = listOf("device_status"),
        )),
    )

    fun find(key: String?): RuleSpec? = all.firstOrNull { it.key == key }?.spec

    /** The trigger kinds the manual editor can construct without raw JSON. */
    enum class Kind { TimeAt, EveryMinutes, Wifi, Bluetooth, Power, BatteryLow, Headset, Screen, Notification, AppOpened, Geofence }

    fun kindOf(t: Trigger): Kind = when (t) {
        is Trigger.Time -> if (t.everyMinutes != null) Kind.EveryMinutes else Kind.TimeAt
        is Trigger.Wifi -> Kind.Wifi
        is Trigger.Bluetooth -> Kind.Bluetooth
        is Trigger.Power -> Kind.Power
        is Trigger.BatteryLow -> Kind.BatteryLow
        is Trigger.Headset -> Kind.Headset
        is Trigger.Screen -> Kind.Screen
        is Trigger.Notification -> Kind.Notification
        is Trigger.AppOpened -> Kind.AppOpened
        is Trigger.Geofence -> Kind.Geofence
    }
}
