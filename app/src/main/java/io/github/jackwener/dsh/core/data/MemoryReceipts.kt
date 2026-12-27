package io.github.jackwener.dsh.core.data

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

/** Read-only account of what memory snapshot entered a prompt. Stores keys/counts only, never values. */
data class MemoryReceipt(
    val sessionId: String,
    val time: Long,
    val keys: List<String>,
    val injected: Int,
    val omitted: Int,
    val tokens: Int,
    val expired: Int = 0,
)

object MemoryReceipts {
    /** Parse the app-local `app/memory` event; older records without injected/omitted/tokens still parse. */
    fun parse(e: EventEntity): MemoryReceipt? = runCatching {
        val d = RpcJson.parseToJsonElement(e.json) as JsonObject
        val keys = d["keys"]?.jsonArray?.mapNotNull { it.jsonPrimitive.content } ?: emptyList()
        val count = d["count"]?.jsonPrimitive?.content?.toIntOrNull() ?: keys.size
        val injected = d["injected"]?.jsonPrimitive?.content?.toIntOrNull() ?: keys.size
        val omitted = d["omitted"]?.jsonPrimitive?.content?.toIntOrNull() ?: (count - keys.size).coerceAtLeast(0)
        val tokens = d["tokens"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
        val expired = d["expired"]?.jsonPrimitive?.content?.toIntOrNull() ?: 0
        MemoryReceipt(e.sessionId, e.time, keys, injected, omitted, tokens, expired)
    }.getOrNull()
}
