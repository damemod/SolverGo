package io.github.jackwener.dsh.core.session

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * RFC 9396 风格的结构化授权细节投影：把一次能力调用的参数映射为「动作 + 多字段语义」，
 * 供审批卡展示与审计摘要使用。纯函数、无 Android 依赖，JVM 可测。
 *
 * 只做确定性映射：无法解析或字段缺失时 [confidence] = false，绝不猜测语义。
 * 展示前由调用方先过 [InvisibleText.strip]。
 */
object ApprovalIntent {
    enum class FieldKey {
        ACTION, TARGET, PATH, DESTINATION, CONTENT, COMMAND, RECIPIENT, PACKAGE,
        URL, KEY, VALUE, MODE, QUERY, TEXT, DIRECTION, WHEN, SCOPE, NOTE,
    }

    data class Field(val key: FieldKey, val value: String)

    data class Data(val fields: List<Field>, val confidence: Boolean) {
        /** 展示内容的确定性摘要（FNV-1a 64-bit），用于绑定用户所见语义与执行参数。 */
        fun digest(): String {
            val payload = fields.joinToString("\n") { it.key.name + "=" + it.value }
            var h = -3750763034362895579L
            for (b in payload.toByteArray(Charsets.UTF_8)) h = (h xor (b.toLong() and 0xff)) * 1099511628211L
            return java.lang.Long.toHexString(h)
        }
    }

    private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.b(k: String): Boolean? = (this[k] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()
    private fun JsonObject.arr(k: String): List<String> = (this[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
    private fun String.cut(max: Int = 160) = if (length <= max) this else take(max) + "…"
    private fun List<Field>.distinctValues(): List<Field> = distinctBy { it.key to it.value }

    fun project(tool: String, argsJson: String?): Data {
        val a = parseArgs(argsJson) ?: return Data(emptyList(), confidence = false)
        val f = mutableListOf<Field>()
        fun add(key: FieldKey, value: String?) { if (!value.isNullOrBlank()) f += Field(key, value.cut()) }
        fun addAll(vararg pairs: Pair<FieldKey, String?>) = pairs.forEach { (k, v) -> add(k, v) }

        when {
            tool == "adb_op" -> {
                add(FieldKey.COMMAND, a.s("op"))
                (a["args"] as? JsonObject)?.entries?.take(6)?.forEach { (k, v) ->
                    add(FieldKey.NOTE, k + ": " + ((v as? JsonPrimitive)?.contentOrNull ?: v.toString().cut(80)))
                }
            }
            tool in setOf("bash", "pwsh", "shell", "adb_shell", "termux_run") -> {
                add(FieldKey.COMMAND, a.s("command"))
                add(FieldKey.SCOPE, listOfNotNull(a.s("cwd") ?: a.s("workdir"), a.s("timeoutMs")?.let { it + "ms" }).joinToString(" · "))
            }
            tool in setOf("file_write", "write", "edit", "str_replace_editor", "file_edit") -> {
                add(FieldKey.PATH, a.s("path") ?: a.s("file_path"))
                add(FieldKey.DESTINATION, a.s("from"))
                add(FieldKey.CONTENT, a.s("content") ?: a.s("old_string")?.let { "old: " + it })
                add(FieldKey.MODE, a.s("mode"))
            }
            tool in setOf("file_delete", "file_delete_probe", "file_delete_confirm", "file_mkdir", "file_list", "file_stat", "file_read", "read", "read_image", "grep", "glob", "file_search") -> {
                add(FieldKey.PATH, a.s("path") ?: a.s("file_path") ?: a.s("paths")?.let { "[" + it + "]" })
                add(FieldKey.QUERY, a.s("pattern") ?: a.s("query"))
                add(FieldKey.MODE, a.s("recursive")?.let { if (it == "true") "recursive" else null })
            }
            tool == "file_move" || tool == "archive_create" || tool == "archive_extract" -> {
                add(FieldKey.PATH, a.s("path") ?: a.s("archive") ?: a.s("paths")?.let { "[" + it + "]" })
                add(FieldKey.DESTINATION, a.s("to") ?: a.s("dest") ?: a.s("output"))
            }
            tool == "screen_tap" -> {
                add(FieldKey.TARGET, listOfNotNull(a.s("node"), a.s("text")?.let { "“" + it + "”" },
                    if (a.s("x") != null && a.s("y") != null) "(" + a.s("x") + ", " + a.s("y") + ")" else null).joinToString(" · "))
                add(FieldKey.MODE, a.s("kind"))
                add(FieldKey.SCOPE, a.s("screen"))
            }
            tool == "screen_type" || tool == "browser_type" -> {
                add(FieldKey.TEXT, a.s("text"))
                add(FieldKey.TARGET, a.s("node") ?: a.s("id"))
                add(FieldKey.MODE, listOfNotNull(a.b("append")?.let { if (it) "append" else "replace" },
                    a.b("submit")?.let { if (it) "submit" else null }).joinToString(" · "))
            }
            tool in setOf("screen_swipe", "screen_scroll", "browser_scroll") -> {
                val coords = listOfNotNull(a.s("x1"), a.s("y1"), a.s("x2"), a.s("y2"))
                add(FieldKey.DIRECTION, a.s("direction") ?: coords.takeIf { it.size == 4 }?.let { "(" + it[0] + ", " + it[1] + ") → (" + it[2] + ", " + it[3] + ")" })
                add(FieldKey.SCOPE, a.s("screen"))
            }
            tool == "screen_key" -> add(FieldKey.KEY, a.s("key"))
            tool == "screen_set_wheel" -> addAll(FieldKey.VALUE to a.s("value"), FieldKey.TARGET to a.s("node"))
            tool == "sms_send" || tool == "notification_reply" -> {
                add(FieldKey.RECIPIENT, a.s("to") ?: a.s("package") ?: a.s("key"))
                add(FieldKey.CONTENT, a.s("body") ?: a.s("text"))
            }
            tool == "clipboard_set" || tool == "app_note" -> add(FieldKey.CONTENT, a.s("text"))
            tool in setOf("app_launch", "app_open_link", "app_send_intent", "share_to_app") -> {
                add(FieldKey.PACKAGE, a.s("package"))
                add(FieldKey.ACTION, a.s("action") ?: a.s("uri"))
                add(FieldKey.CONTENT, a.s("text"))
            }
            tool in setOf("browser_open", "web_fetch", "browser_click") -> {
                add(FieldKey.URL, a.s("url"))
                add(FieldKey.TARGET, a.s("id"))
            }
            tool == "web_search" || tool == "contacts_search" || tool == "app_list" -> add(FieldKey.QUERY, a.s("query"))
            tool == "setting_put" -> {
                add(FieldKey.KEY, listOfNotNull(a.s("namespace"), a.s("key")).joinToString("."))
                add(FieldKey.VALUE, a.s("value"))
            }
            tool in setOf("volume_set", "brightness_set", "wifi_toggle", "bluetooth_toggle", "mobile_data_toggle", "flashlight", "dnd_set", "sound_mode") -> {
                add(FieldKey.VALUE, a.s("percent")?.let { it + "%" } ?: a.s("on")?.let { if (it == "true") "on" else "off" } ?: a.s("mode"))
                add(FieldKey.SCOPE, a.s("stream"))
            }
            tool == "alarm_set" -> add(FieldKey.WHEN, a.s("hour")?.let { h -> "%02d:%02d".format(h.toIntOrNull() ?: 0, a.s("minute")?.toIntOrNull() ?: 0) })
            tool in setOf("rule_create", "rule_update", "rule_delete") -> {
                add(FieldKey.TARGET, (a["rule"] as? JsonObject)?.s("name") ?: a.s("id"))
                add(FieldKey.SCOPE, a.arr("allowedTools").takeIf { it.isNotEmpty() }?.joinToString(", "))
            }
            tool == "media_control" -> add(FieldKey.ACTION, a.s("action"))
            tool == "calendar_add" || tool == "calendar_new_event" -> addAll(FieldKey.TEXT to a.s("title"), FieldKey.WHEN to (a.s("start") ?: a.s("time")))
            else -> {
                // 非内置工具（插件/MCP）：逐项列出全部标量字段，而不是只取第一个。
                a.entries.take(8).forEach { (k, v) ->
                    val value = (v as? JsonPrimitive)?.contentOrNull ?: v.toString().cut(80)
                    val key = when (k.lowercase()) {
                        "url", "uri" -> FieldKey.URL
                        "path", "file_path" -> FieldKey.PATH
                        "to", "recipient" -> FieldKey.RECIPIENT
                        "text", "body", "content" -> FieldKey.CONTENT
                        "package", "app" -> FieldKey.PACKAGE
                        "query" -> FieldKey.QUERY
                        "command", "cmd" -> FieldKey.COMMAND
                        "mode", "action" -> FieldKey.MODE
                        else -> FieldKey.NOTE
                    }
                    add(key, k + ": " + value)
                }
            }
        }
        val unique = f.distinctValues()
        return Data(unique, confidence = unique.isNotEmpty())
    }
}