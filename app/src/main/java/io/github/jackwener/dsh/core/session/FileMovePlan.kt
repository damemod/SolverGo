package io.github.jackwener.dsh.core.session

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.buildJsonObject
import io.github.jackwener.dsh.core.engine.RpcJson

/**
 * F-19 文件整理计划表：把一次批量 `file_move` 的 `items` 投影成可逐条勾选的只读计划，
 * 用户勾选后由 App 侧生成**收窄后的新调用**（原批次拒绝，不执行任何未勾选行）。
 *
 * 纯函数、无 Android 依赖、不新增工具/权限/导出面；[Plan.display] 复用 [ApprovalIntent] 的
 * 单一语义投影，让「看到的行」与「执行的行」共享同一份确定性摘要（C5 双绑定）。
 */
object FileMovePlan {
    /** 超过这个行数就不生成勾选计划，避免展示不全却执行全部（审批卡仍显示 raw args 与截断标记）。 */
    const val MAX_ROWS = 50

    data class Entry(val from: String, val to: String)

    data class Plan(val items: List<Entry>, val copy: Boolean) {
        /** Canonical `file_move` args containing only the checked rows, in their original order. */
        fun narrowed(selected: Set<Int>): JsonObject? {
            val picked = selected.sorted().mapNotNull { items.getOrNull(it) }
            if (picked.isEmpty()) return null
            return buildJsonObject {
                put("items", JsonArray(picked.map { e ->
                    buildJsonObject {
                        put("from", JsonPrimitive(e.from))
                        put("to", JsonPrimitive(e.to))
                    }
                }))
                if (copy) put("copy", JsonPrimitive(true))
            }
        }

        /** Exact semantics shown for the checked rows (the displayed half of the C5 consent binding). */
        fun display(selected: Set<Int>): ApprovalIntent.Data {
            val fields = mutableListOf<ApprovalIntent.Field>()
            if (copy) fields += ApprovalIntent.Field(ApprovalIntent.FieldKey.MODE, "copy")
            selected.sorted().forEach { i ->
                val e = items[i]
                fields += ApprovalIntent.Field(ApprovalIntent.FieldKey.PATH, e.from)
                fields += ApprovalIntent.Field(ApprovalIntent.FieldKey.DESTINATION, e.to)
            }
            return ApprovalIntent.Data(fields, confidence = true, truncated = false)
        }
    }

    fun parse(args: JsonObject): Plan? {
        val arr = args["items"] as? JsonArray ?: return null
        if (arr.isEmpty() || arr.size > MAX_ROWS) return null
        val items = arr.map { el ->
            val o = el as? JsonObject ?: return null
            val from = (o["from"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
            val to = (o["to"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
            Entry(from, to)
        }
        val copy = (args["copy"] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull() == true
        return Plan(items, copy)
    }

    /** Indices the user checked in the approval card, bounded to [rowCount]; null when empty or malformed. */
    fun parseSelection(json: String?, rowCount: Int): Set<Int>? {
        val o = runCatching { RpcJson.parseToJsonElement(json.orEmpty()) as? JsonObject }.getOrNull() ?: return null
        val arr = o["selected"] as? JsonArray ?: return null
        return arr.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.toIntOrNull() }
            .filter { it in 0 until rowCount }.toSet().takeIf { it.isNotEmpty() }
    }

    /** Stable FNV-1a digest of the exact args that will execute. */
    fun argsDigest(args: JsonObject): String {
        var h = -3750763034362895579L
        for (b in args.toString().toByteArray(Charsets.UTF_8)) h = (h xor (b.toLong() and 0xff)) * 1099511628211L
        return java.lang.Long.toHexString(h)
    }
}
