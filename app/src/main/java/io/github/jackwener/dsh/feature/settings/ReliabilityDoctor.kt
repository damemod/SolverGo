package io.github.jackwener.dsh.feature.settings

import android.content.Context
import android.content.Intent
import android.os.PowerManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.jackwener.dsh.core.data.RuleDao
import io.github.jackwener.dsh.core.engine.EngineDiagnostics
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.model.RuleSpec
import io.github.jackwener.dsh.core.model.Trigger
import io.github.jackwener.dsh.core.trigger.RuleMonitorService
import io.github.jackwener.dsh.core.trigger.TriggerHub
import io.github.jackwener.dsh.service.DshInputMethodService

/**
 * Doctor rows for background reliability, split by home page (v0.3): the automation run conditions
 * (battery exemption as a hard dependency of automations, the rule monitor, geofence backend) live
 * on the automation page 「运行条件」; the engine doctor keeps only run-relevant rows (the crash
 * breaker and the optional keyboard). Permission/channel rows belong to the permissions tab and
 * 手机操控, engine state to the engine top card, the exit record to the engine page itself.
 */
object ReliabilityDoctor {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun rules(): RuleDao
        fun triggers(): TriggerHub
        fun engine(): EngineManager
    }

    /**
     * The automation page's 运行条件 rows for [specs] (the enabled rules): battery exemption, the rule
     * monitor when a hardware trigger needs it, and the geofence backend. Pure so the gating is
     * unit-testable; [runConditionChecks] wraps it with the device reads.
     */
    fun runConditionRows(
        zh: Boolean,
        specs: List<RuleSpec>,
        batteryExempt: Boolean,
        monitorRunning: Boolean,
        monitorStartRefused: Boolean,
        geofencing: Boolean,
        batteryFix: Intent? = null,
    ): List<DoctorCheck> {
        val out = mutableListOf<DoctorCheck>()
        if (specs.isEmpty()) return out
        out += DoctorCheck(if (zh) "自动化：不受电池优化限制（必需）" else "Automations: unrestricted battery (required)", batteryExempt,
            when {
                batteryExempt -> if (zh) "后台触发可以直接启动引擎" else "Triggers can start the engine in the background"
                zh -> "未豁免时 Android 会拒绝在后台启动引擎，自动化只能降级为“点此执行”通知"
                else -> "Without it Android refuses to start the engine from the background; automations degrade to a tap-to-run notification"
            }, batteryFix)
        val needsMonitor = specs.any { it.trigger is Trigger.Wifi || it.trigger is Trigger.Bluetooth || it.trigger is Trigger.Power ||
            it.trigger is Trigger.BatteryLow || it.trigger is Trigger.Headset || it.trigger is Trigger.Screen }
        if (needsMonitor) out += DoctorCheck(if (zh) "规则监听服务" else "Rule monitor", monitorRunning,
            when {
                monitorRunning -> if (zh) "运行中" else "Running"
                monitorStartRefused -> if (zh) "系统拒绝在后台启动；打开 DSH 一次或授予电池豁免" else "Start refused in the background; open DSH or grant the battery exemption"
                else -> if (zh) "未运行" else "Not running"
            })
        if (specs.any { it.trigger is Trigger.Geofence }) out += DoctorCheck(if (zh) "地点触发" else "Place triggers", if (geofencing) true else null,
            if (geofencing) (if (zh) "使用 Google Play 服务地理围栏" else "Google Play services geofencing")
            else if (zh) "无 Play 服务：使用系统位置提醒，后台可能延迟数分钟触发" else "No Play services: platform proximity alerts, may fire minutes late in the background")
        return out
    }

    /** 运行条件 as rendered on the automation page: device reads around [runConditionRows] (no new permissions, no scheduling changes). */
    fun runConditionChecks(context: Context, zh: Boolean, specs: List<RuleSpec>): List<DoctorCheck> {
        val exempt = context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
        val battery = PermissionCatalog.byId("battery")
        val gms = EntryPointAccessors.fromApplication(context, Deps::class.java).triggers().playServicesGeofencing
        return runConditionRows(zh, specs, exempt, RuleMonitorService.running, RuleMonitorService.lastStartRefused, gms,
            battery?.intent?.invoke(context))
    }

    /** The engine doctor's rows: crash protection and the optional keyboard (collectExits stays the one reader of the exit records). */
    suspend fun engineChecks(context: Context, zh: Boolean): List<DoctorCheck> {
        val deps = EntryPointAccessors.fromApplication(context, Deps::class.java)
        deps.engine().collectExits()
        val out = mutableListOf<DoctorCheck>()
        val restarts = deps.engine().restarts
        if (restarts.open || restarts.recentFailures > 0) out += DoctorCheck(if (zh) "引擎崩溃保护" else "Engine crash protection", !restarts.open,
            if (restarts.open) (if (zh) "引擎连续崩溃 ${restarts.recentFailures} 次，已暂停自动重启；点“重启引擎”重试" else "Engine crashed ${restarts.recentFailures} times; automatic restarts paused — use Restart engine")
            else if (zh) "最近崩溃 ${restarts.recentFailures} 次，已自动恢复" else "${restarts.recentFailures} recent crash(es), recovered")
        out += DoctorCheck(if (zh) "DSH 输入法（可选）" else "DSH keyboard (optional)", null,
            when {
                DshInputMethodService.isCurrent(context) -> if (zh) "当前输入法" else "Current keyboard"
                else -> if (zh) "WebView/Flutter 等输入框的兜底；有 Shizuku 时自动切换" else "Fallback for WebView/Flutter fields; switched automatically with Shizuku"
            })
        return out
    }

    /** Full text of the newest exit record (About → crash record). */
    fun lastExitText(context: Context): String? = EngineDiagnostics.exitRecords(context).firstOrNull()?.file?.readText()?.take(6000)
}
