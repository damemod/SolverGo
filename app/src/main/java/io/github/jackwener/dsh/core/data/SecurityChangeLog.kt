package io.github.jackwener.dsh.core.data

import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json

/**
 * One audited security/privacy setting change. Only the setting key and a credential-free summary
 * are stored — never keys, regex bodies, SAF URIs, notification text or other raw values.
 */
@Serializable
data class SecurityChange(
    val time: Long,
    val key: String,
    val summary: String,
)

/** Bounded append log kept in the existing settings DataStore (no new table or DataStore). */
object SecurityChangeLog {
    const val MAX = 200
    private val json = Json { ignoreUnknownKeys = true }
    private val list = ListSerializer(SecurityChange.serializer())

    fun append(current: List<SecurityChange>, entry: SecurityChange): List<SecurityChange> =
        (current + entry).takeLast(MAX)

    /** Writes that restate the previous value (same key and summary) add no new information. */
    fun record(current: List<SecurityChange>, entry: SecurityChange): List<SecurityChange> {
        val last = current.lastOrNull()
        return if (last != null && last.key == entry.key && last.summary == entry.summary) current else append(current, entry)
    }

    /** Unreadable or future-format data reads as empty; the setting write itself is never blocked. */
    fun parse(raw: String?): List<SecurityChange> =
        raw?.let { runCatching { json.decodeFromString(list, it) }.getOrNull() }?.takeLast(MAX) ?: emptyList()

    fun encode(entries: List<SecurityChange>): String = json.encodeToString(list, entries.takeLast(MAX))

    fun onOff(on: Boolean): String = if (on) "on" else "off"
    fun count(n: Int, unit: String): String = "$n $unit"
}
