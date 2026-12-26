package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.RpcJson
import io.github.jackwener.dsh.core.model.Risk
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * Deterministic account of what a stopped run actually did (borrowed from Mika's StopSummary,
 * simplified to an event-only projection: no model call, no arguments or screen text echoed).
 *
 * A stop can happen mid-way through a batch of outward actions. The user needs to know, without
 * reopening the trajectory, how many calls finished, how many changed something, whether any failed,
 * and which calls had no result before the stop. Everything here is derived from the session event
 * log and the descriptor's own [Risk], so the summary is auditable, bounded, and cannot launder
 * untrusted tool output into the conversation.
 */
object StopSummary {
    data class Event(val seq: Long, val type: String, val json: String)

    data class Report(
        val done: Int,
        val changed: Int,
        val errors: Int,
        val pending: List<String>,
        val summary: String?,
    )

    /**
     * [riskOf] supplies the tool's declared risk (null for unknown tools, counted as changed so a
     * stop never under-reports an action). Only tool names and counts are emitted — never arguments,
     * results, assistant text or screen content.
     */
    fun fromEvents(events: List<Event>, riskOf: (String) -> Risk?, maxChars: Int = 600): Report {
        val calls = LinkedHashMap<String, String>()
        val results = HashSet<String>()
        var done = 0
        var changed = 0
        var errors = 0
        for (e in events) {
            val obj = runCatching { RpcJson.parseToJsonElement(e.json) as? JsonObject }.getOrNull() ?: continue
            when (e.type) {
                "tool/call" -> {
                    val id = obj.s("callId") ?: "c${e.seq}"
                    val name = obj.s("name") ?: continue
                    calls[id] = name
                }
                "tool/result" -> {
                    val msg = obj["message"] as? JsonObject
                    val id = msg?.s("toolCallId") ?: continue
                    if (!results.add(id)) continue
                    val isError = msg.b("isError") == true || obj["error"] != null
                    if (isError) { errors++; continue }
                    done++
                    val risk = riskOf(calls[id] ?: "")
                    if (risk != Risk.read) changed++
                }
            }
        }
        val pending = calls.filterKeys { it !in results }.values.toList().distinct()
        val parts = buildList {
            // Pure reads with no failures or pending calls need no account: reporting them would be
            // noise on a stop that changed nothing.
            if (done > 0 && (changed > 0 || errors > 0)) {
                add(buildString {
                    append("已完成 $done 次工具调用")
                    if (changed > 0) append("（其中 $changed 次改动或发送）")
                    if (errors > 0) append("，$errors 次失败")
                })
            }
            if (pending.isNotEmpty()) {
                add("未完成：" + pending.take(3).joinToString("、") + if (pending.size > 3) " 等 ${pending.size} 项" else "")
            }
        }
        val text = parts.joinToString("；").take(maxChars).takeIf { it.isNotBlank() }
        return Report(done, changed, errors, pending, text)
    }

    private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.b(k: String): Boolean? = (this[k] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()
}
