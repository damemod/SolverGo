package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Which skill (if any) a turn loaded before a rule was created.
 *
 * Display-only provenance: the automation rule row and `rule_list` show it so the user can see
 * where a rule came from and delete it together with the skill. It is never read by any
 * authorization decision — a skill is instruction text, not a grant — and a rule's own scope,
 * trigger and allowed tools are still everything that decides what it may do.
 */
object SkillProvenance {
    /** Longest skill name kept; anything longer is cut, the name is a label rather than an input. */
    const val MAX = 64
    const val SKILL_TOOL = "skill"

    /** The skill a `skill` tool call loads from its own arguments, or null when they name none. */
    fun skillName(arguments: String?): String? {
        val obj = arguments?.let { runCatching { RpcJson.parseToJsonElement(it) as? JsonObject }.getOrNull() }
            ?: return null
        return ((obj["name"] ?: obj["skill"]) as? JsonPrimitive)?.contentOrNull
            ?.trim()?.take(MAX)?.takeIf { it.isNotEmpty() }
    }

    /**
     * The most recent skill loaded in the current turn, scanning [events] backwards. The scan stops
     * at the previous user message or turn boundary, so a skill from an earlier turn never labels
     * a rule created later.
     */
    fun recent(events: List<LoggedEvent>): String? {
        for (e in events.asReversed()) {
            if (e.type == "tool/call" && e.data.s("name") == SKILL_TOOL) {
                return skillName(e.data.s("arguments"))
            }
            if (isBoundary(e)) return null
        }
        return null
    }

    private fun isBoundary(e: LoggedEvent): Boolean =
        e.type == "user/message" || e.type == "app/user" || e.type == "turn/start" || e.type == "turn/end"
}
