package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.data.EventEntity
import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonObject

/** One row of the command-frequency card. [ratio] is this command's share of all tool calls. */
data class FrequencyRow(val command: String, val count: Int, val ratio: Float)

/** Shared aggregation for both the global and the per-session frequency card. */
data class FrequencySummary(val total: Int, val distinct: Int, val top: List<FrequencyRow>) {
    val isEmpty: Boolean get() = total == 0
}

/**
 * Counts tool/command calls from raw session events. Both the global card (DB [EventEntity]) and the
 * session card (in-memory [LoggedEvent]) call this same pure reducer so "frequency" has one definition.
 * Only event metadata is read: no argument values, no user text, no tool results leave the local aggregate.
 */
object CommandFrequency {
    const val TOOL_CALL = "tool/call"
    private const val ADB_OP = "adb_op"
    /** CommandCatalog op names are uppercase identifiers; reject anything else before display. */
    private val OP_NAME = Regex("^[A-Z][A-Z0-9_]{0,39}$")

    /** Session card: in-memory projected events (already parsed JSON). */
    fun summarize(events: List<LoggedEvent>, limit: Int = 8): FrequencySummary = reduce(
        events.asSequence().map { it.type to it.data }, limit,
    )

    /** Global card: raw DB rows; parses only `tool/call` payloads lazily. */
    fun summarizeEntities(events: List<EventEntity>, limit: Int = 8): FrequencySummary = reduce(
        events.asSequence().map { e ->
            e.type to if (e.type == TOOL_CALL) runCatching {
                RpcJson.parseToJsonElement(e.json) as? JsonObject
            }.getOrNull() else null
        }, limit,
    )

    private fun reduce(rows: Sequence<Pair<String, JsonObject?>>, limit: Int): FrequencySummary {
        val counts = LinkedHashMap<String, Int>()
        var total = 0
        for ((type, data) in rows) {
            if (type != TOOL_CALL || data == null) continue
            val name = data.s("name")?.takeIf { it.isNotBlank() } ?: continue
            val key = if (name == ADB_OP) {
                val op = parseArgs(data.s("arguments"))?.s("op")
                    ?.takeIf { OP_NAME.matches(it) }
                if (op != null) "$ADB_OP·$op" else name
            } else name
            counts[key] = (counts[key] ?: 0) + 1
            total++
        }
        val sorted = counts.entries.sortedWith(
            compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key },
        )
        val top = sorted.take(limit.coerceAtLeast(0)).map {
            FrequencyRow(it.key, it.value, if (total == 0) 0f else it.value.toFloat() / total)
        }
        return FrequencySummary(total, counts.size, top)
    }
}
