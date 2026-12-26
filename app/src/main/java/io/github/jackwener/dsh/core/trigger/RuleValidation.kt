package io.github.jackwener.dsh.core.trigger

import io.github.jackwener.dsh.core.model.Condition
import io.github.jackwener.dsh.core.model.RuleAction
import io.github.jackwener.dsh.core.model.RuleSpec
import io.github.jackwener.dsh.core.model.Trigger
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.capability.ToolDescriptor
import io.github.jackwener.dsh.core.capability.CommandCatalog
import io.github.jackwener.dsh.core.capability.tools.ShellHardline
import io.github.jackwener.dsh.core.session.FileMovePlan
import io.github.jackwener.dsh.core.session.OutwardClassification
import io.github.jackwener.dsh.core.session.PermissionGate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.time.LocalTime
import java.time.format.DateTimeFormatter

/** Lenient wall-clock parsing for rules: "7:30", "07:30", "7:30:00". Never throws. */
object RuleTime {
    private val formats = listOf("H:mm", "HH:mm", "H:mm:ss").map { DateTimeFormatter.ofPattern(it).withResolverStyle(java.time.format.ResolverStyle.STRICT) }
    fun parse(s: String?): LocalTime? {
        val t = s?.trim()?.replace('：', ':') ?: return null
        for (f in formats) runCatching { return LocalTime.parse(t, f) }
        return null
    }
    fun format(t: LocalTime): String = "%02d:%02d".format(t.hour, t.minute)
}

/** Tools whose arguments only the engine's policy checks (plugin-guard hardline): never direct rule steps. */
val ENGINE_ONLY_STEP_TOOLS = setOf("adb_shell", "termux_run")

class RuleSpecException(val problems: List<String>) : Exception(problems.joinToString("; "))

data class RuleImpactTool(
    val name: String,
    val risk: Risk,
    val outward: Boolean,
    val alwaysAsks: Boolean,
    /** Literal paths/packages/URLs the step arguments name; shown so a rule's reach is not just its tool names. */
    val scopes: List<String> = emptyList(),
)

/** Static, read-only reachability summary shown before a rule is saved; never executes anything. */
data class RuleImpact(val tools: List<RuleImpactTool>)

/** A non-blocking warning: another saved rule can fire on the same trigger. */
data class RuleConflict(val ruleId: Long, val name: String, val reason: String)

private val SCOPE_KEYS = setOf(
    "path", "file_path", "paths", "from", "to", "dest", "to_path", "destination",
    "package", "packageName", "uri", "url", "app",
)

private fun JsonPrimitive.stringOrNull(): String? = contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

private fun stepScopes(args: JsonObject): List<String> {
    val out = mutableListOf<String>()
    fun addValue(v: Any?) {
        when (v) {
            is JsonPrimitive -> v.stringOrNull()?.let { out += it.take(120) }
            is JsonArray -> v.forEach { addValue(it) }
        }
    }
    args.forEach { (k, v) ->
        if (k in SCOPE_KEYS) addValue(v)
        if (k == "items") (v as? JsonArray)?.forEach { el ->
            val o = el as? JsonObject ?: return@forEach
            o["from"]?.let(::addValue)
            o["to"]?.let(::addValue)
        }
    }
    return out
}

/** Uses the same capability descriptors and gate predicates as runtime; no second risk model. */
fun analyzeRuleImpact(spec: RuleSpec, tools: Map<String, ToolDescriptor>): RuleImpact {
    val names = buildList {
        addAll(spec.allowedTools)
        when (val a = spec.action) {
            is RuleAction.Steps -> addAll(a.steps.map { it.tool })
            is RuleAction.Agent -> Unit
        }
    }.distinct()
    val scopes = mutableMapOf<String, MutableList<String>>()
    (spec.action as? RuleAction.Steps)?.steps?.forEach { step ->
        scopes.getOrPut(step.tool) { mutableListOf() }.addAll(stepScopes(step.args))
    }
    return RuleImpact(names.mapNotNull { name ->
        val d = tools[name] ?: return@mapNotNull null
        RuleImpactTool(
            name = name,
            risk = d.risk,
            outward = OutwardClassification.alwaysOutward(name),
            alwaysAsks = !PermissionGate.unattendedAllows(name, d.risk),
            scopes = scopes[name].orEmpty().distinct().take(6),
        )
    })
}

/**
 * Checks a RuleSpec before it is stored, and returns it normalized (times as HH:mm, step tools added
 * to allowedTools). Throws [RuleSpecException] listing every problem in model-readable form.
 */
fun validateRule(
    spec: RuleSpec, knownTools: Set<String>, now: Long = System.currentTimeMillis(),
    blockedTools: Set<String> = emptySet(),
): RuleSpec {
    val p = mutableListOf<String>()
    if (spec.name.isBlank()) p += "name must not be empty"
    fun time(field: String, v: String?): String? {
        if (v == null) return null
        val t = RuleTime.parse(v)
        if (t == null) { p += "$field '$v' is not a time; use 24-hour \"HH:mm\" such as \"07:30\" (00:00–23:59)"; return v }
        return RuleTime.format(t)
    }
    fun days(field: String, d: List<Int>) { if (d.any { it !in 1..7 }) p += "$field must be numbers 1..7 (Mon=1 … Sun=7), got $d" }

    val trigger = when (val t = spec.trigger) {
        is Trigger.Time -> {
            val set = listOfNotNull(t.at, t.everyMinutes, t.onceAtEpochMs).size
            if (set != 1) p += "time trigger needs exactly one of \"at\" (HH:mm), \"everyMinutes\" (>=15) or \"onceAtEpochMs\""
            days("trigger.days", t.days)
            if (t.everyMinutes != null && t.everyMinutes < RuleSpec.MIN_EVERY_MINUTES) p += "everyMinutes must be at least ${RuleSpec.MIN_EVERY_MINUTES}, got ${t.everyMinutes}"
            if (t.onceAtEpochMs != null && t.onceAtEpochMs <= now) p += "onceAtEpochMs is in the past"
            if (t.days.isNotEmpty() && t.at == null) p += "\"days\" only applies together with \"at\""
            t.copy(at = time("trigger.at", t.at))
        }
        is Trigger.Screen -> t.also { if (it.event !in setOf("on", "off", "unlock")) p += "screen.event must be \"on\", \"off\" or \"unlock\", got \"${it.event}\"" }
        is Trigger.BatteryLow -> t.also { if (it.percent !in 1..99) p += "battery_low.percent must be 1..99, got ${it.percent}" }
        is Trigger.Geofence -> t.also {
            if (it.lat !in -90.0..90.0 || it.lng !in -180.0..180.0) p += "geofence lat/lng out of range"
            if (it.radiusM !in 50f..100_000f) p += "geofence.radiusM must be 50..100000 metres (100+ recommended), got ${it.radiusM}"
        }
        is Trigger.AppOpened -> t.also { if (it.packageName.isBlank()) p += "app_opened.packageName must not be empty" }
        is Trigger.Notification -> t.copy(packageName = t.packageName?.takeIf { it.isNotBlank() }, keyword = t.keyword?.takeIf { it.isNotBlank() })
        else -> t
    }
    val conditions = spec.conditions.map { c ->
        when (c) {
            is Condition.TimeRange -> c.copy(from = time("time_range.from", c.from) ?: c.from, to = time("time_range.to", c.to) ?: c.to)
            is Condition.Days -> c.also { days("days condition", it.days) }
            is Condition.Battery -> c.also {
                if ((it.min != null && it.min !in 0..100) || (it.max != null && it.max !in 0..100)) p += "battery condition min/max must be 0..100"
                if (it.min != null && it.max != null && it.min > it.max) p += "battery condition min must be <= max"
            }
            is Condition.Charging -> c
        }
    }
    if (spec.cooldownSeconds !in 0..RuleSpec.MAX_COOLDOWN_SECONDS) p += "cooldownSeconds must be 0..${RuleSpec.MAX_COOLDOWN_SECONDS}, got ${spec.cooldownSeconds}"
    if (spec.dailyLimit < 0) p += "dailyLimit must be >= 0 (0 = unlimited), got ${spec.dailyLimit}"
    var allowed = spec.allowedTools.map { it.trim() }.filter { it.isNotEmpty() }
    when (val a = spec.action) {
        is RuleAction.Agent -> if (a.prompt.isBlank()) p += "agent action needs a non-empty prompt"
        is RuleAction.Steps -> {
            if (a.steps.isEmpty()) p += "steps action needs at least one step"
            a.steps.map { it.tool }.filter { it !in knownTools }.distinct().takeIf { it.isNotEmpty() }?.let { p += "unknown step tool(s): ${it.joinToString()}" }
            // A step runs without the engine, so the hardline command checks would not see it.
            a.steps.map { it.tool }.filter { it in ENGINE_ONLY_STEP_TOOLS }.distinct().takeIf { it.isNotEmpty() }
                ?.let { p += "${it.joinToString()} cannot be a direct step (DSH checks its commands in the engine); use an agent action that calls it" }
            // Static pre-flight for step shapes that can never run unattended as written.
            a.steps.forEachIndexed { i, step ->
                val label = "step ${i + 1} (${step.tool})"
                if (step.tool == "file_delete_confirm") {
                    p += "$label needs a fresh token from file_delete_probe; use an agent action or separate interactive step"
                }
                if (step.tool == "file_move" && FileMovePlan.parse(step.args) == null) {
                    p += "$label needs a non-empty \"items\" list of {from,to} (at most ${FileMovePlan.MAX_ROWS})"
                }
                if (step.tool == "adb_op") {
                    val op = (step.args["op"] as? JsonPrimitive)?.stringOrNull()
                    if (op == null || CommandCatalog.op(op) == null) {
                        p += "$label needs a valid \"op\" name from the adb_op command catalog"
                    }
                }
                step.args.forEach { (key, value) ->
                    if (key == "command" || key == "cmd" || key == "shell" || key == "script") {
                        val command = (value as? JsonPrimitive)?.stringOrNull() ?: return@forEach
                        ShellHardline.check(command)?.let { v ->
                            p += "$label is refused by ShellHardline (${v.rule}): ${v.reason}"
                        }
                    }
                }
            }
            allowed = allowed + a.steps.map { it.tool }
        }
    }
    val blockedUsed = allowed.filter { it in blockedTools }.distinct()
    if (blockedUsed.isNotEmpty())
        p += "${blockedUsed.joinToString()} cannot run unattended (needs explicit user confirmation); use an agent action that asks the user instead"
    // allowedTools may also name engine built-ins (web_search, read, …), so unknown names are not an error.
    if (p.isNotEmpty()) throw RuleSpecException(p)
    return spec.copy(trigger = trigger, conditions = conditions, allowedTools = allowed.distinct())
}

private fun timeOverlap(a: Trigger.Time, b: Trigger.Time): Boolean {
    fun sameAt(x: String?, y: String?): Boolean {
        if (x == null || y == null) return false
        val tx = RuleTime.parse(x) ?: return x == y
        val ty = RuleTime.parse(y) ?: return false
        return tx == ty
    }
    if (sameAt(a.at, b.at)) {
        val da = a.days.ifEmpty { (1..7).toList() }
        val db = b.days.ifEmpty { (1..7).toList() }
        if (da.any { it in db }) return true
    }
    if (a.onceAtEpochMs != null && a.onceAtEpochMs == b.onceAtEpochMs) return true
    return a.everyMinutes != null && a.everyMinutes == b.everyMinutes
}

private fun triggersOverlap(a: Trigger, b: Trigger): Boolean = when {
    a is Trigger.Time && b is Trigger.Time -> timeOverlap(a, b)
    else -> a == b
}

/** Non-blocking conflict check; [others] are the saved rules (id to decoded spec). */
fun ruleConflicts(
    spec: RuleSpec,
    others: List<Pair<Long, RuleSpec?>>,
    excludeId: Long? = null,
): List<RuleConflict> = others.mapNotNull { (id, other) ->
    if (id == excludeId || other == null) return@mapNotNull null
    if (!triggersOverlap(spec.trigger, other.trigger)) return@mapNotNull null
    RuleConflict(id, other.name, "same_trigger")
}
