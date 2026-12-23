package io.github.jackwener.dsh.core.capability

import io.github.jackwener.dsh.core.model.ToolGroup
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** Execution channel of a capability, carried in the descriptor for audit and contract decisions. */
@Serializable
enum class ToolChannel(val id: String) {
    @SerialName("app") APP("app"),
    @SerialName("screen") SCREEN("screen"),
    @SerialName("shell") SHELL("shell"),
    @SerialName("file") FILE("file"),
    @SerialName("browser") BROWSER("browser"),
    @SerialName("network") NETWORK("network"),
    @SerialName("rule") RULE("rule");

    companion object {
        /** Built-in tools inherit their channel from the tool group unless they declare one. */
        fun forGroup(group: ToolGroup): ToolChannel = when (group) {
            ToolGroup.Screen -> SCREEN
            ToolGroup.Files -> FILE
            ToolGroup.Browser -> BROWSER
            ToolGroup.Rules -> RULE
            else -> APP
        }
    }
}

/**
 * A deterministic read probe declared on a [ToolDescriptor]. The capability layer resolves [params]
 * from the call's arguments (`probeParam -> argumentName`, or `=literal`) and runs the named probe
 * before the action ([ToolDescriptor.preflight]) or after it ([ToolDescriptor.postflight]).
 *
 * Keeping probes declarative lets the single capability gate own pre/post-flight without each tool
 * inventing another ad-hoc path. Only structured system facts are read here; free text and OCR
 * never enter an authorization decision.
 */
@Serializable
data class ReadQuery(
    /** Probe name: "setting" (namespace + key) or "package_installed" (package). */
    val probe: String,
    /** Probe parameter name → call argument key, or "=literal". */
    val params: Map<String, String> = emptyMap(),
    /** Call argument key whose value the post-flight readback must equal; null = existence only. */
    @SerialName("expect_arg") val expectArg: String? = null,
)

/** Machine-readable effect codes written to the execution audit record. */
object EffectCode {
    const val PREFLIGHT_FAILED = "preflight_failed"
    const val PREMISE_CHANGED = "premise_changed"
    const val EFFECT_UNVERIFIED = "effect_unverified"
    const val SETTING_IGNORED_BY_ROM = "setting_ignored_by_rom"
}

sealed interface ProbeResult {
    /** The read succeeded; [value] is null when the setting is unset. */
    data class Ok(val value: String?) : ProbeResult

    /** The read succeeded and disproved the call's premise (e.g. the package is not installed). */
    data class PremiseChanged(val reason: String) : ProbeResult

    /** The read itself failed (permission, shell unavailable, timeout): nothing may proceed. */
    data class Failed(val reason: String) : ProbeResult
}

/** Pure argument resolution shared by every probe; JVM-testable. */
object ReadQueries {
    fun value(query: ReadQuery, name: String, args: JsonObject): String? {
        val spec = query.params[name] ?: return null
        if (spec.startsWith("=")) return spec.substring(1)
        return (args[spec] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
    }
}
