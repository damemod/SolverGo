package io.github.jackwener.dsh.core.session

import android.content.Context
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.put

/**
 * App-side queued messages for a running turn. They normally live only in [SessionLive.queue];
 * keeping a small local copy means an app cold start restores what the user queued instead of
 * silently losing it. It shares the private composer-draft preferences (same local-only boundary
 * as [ComposerState] drafts), never runs by itself and is cleared as soon as the queue is consumed.
 */
object QueuePersistence {
    private const val PREFS = "composer_drafts"
    private const val PREFIX = "queue:"
    const val MAX_MESSAGES = 20

    internal fun encode(queue: List<QueuedMessage>): String? {
        if (queue.isEmpty()) return null
        val arr = buildJsonArray {
            queue.take(MAX_MESSAGES).forEach { q ->
                add(buildJsonObject { put("id", q.id); put("text", q.text) })
            }
        }
        return arr.toString()
    }

    /** Malformed or empty values are ignored, never fail the session load. */
    internal fun decode(raw: String?): List<QueuedMessage> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching {
            Json.parseToJsonElement(raw).jsonArray.take(MAX_MESSAGES).mapNotNull { e ->
                val o = e as? JsonObject ?: return@mapNotNull null
                // Only JSON strings are accepted: a number/boolean id is corruption, not a value to coerce.
                val id = (o["id"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() }
                    ?: return@mapNotNull null
                val text = (o["text"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return@mapNotNull null
                if (text.isBlank()) null else QueuedMessage(id, text)
            }
        }.getOrDefault(emptyList())
    }

    fun load(context: Context, sessionId: String): List<QueuedMessage> =
        decode(prefs(context).getString(PREFIX + sessionId, null))

    fun save(context: Context, sessionId: String, queue: List<QueuedMessage>) {
        val p = prefs(context).edit()
        val raw = encode(queue)
        if (raw == null) p.remove(PREFIX + sessionId) else p.putString(PREFIX + sessionId, raw)
        p.apply()
    }

    fun clear(context: Context, sessionId: String) {
        prefs(context).edit().remove(PREFIX + sessionId).apply()
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
