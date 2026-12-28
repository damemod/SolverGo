package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.capability.CommandCatalog
import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * RFC 9396 风格的结构化授权细节投影：把一次能力调用的参数映射为「动作 + 多字段语义」，
 * 供审批卡展示、工具行摘要与审计摘要共用。纯函数、无 Android 依赖，JVM 可测。
 *
 * 单一投影（C5）：审批卡、工具行摘要与 `displayedIntentDigest` 都从 [project] 来，避免
 * `ToolPresentation.summary` 与卡片各写一套映射而漂移。只做确定性映射：无法解析或字段缺失时
 * [Data.confidence] = false，绝不猜测语义；展示前统一过 [InvisibleText.strip]。
 */
object ApprovalIntent {
    enum class FieldKey {
        ACTION, TARGET, PATH, DESTINATION, CONTENT, COMMAND, RECIPIENT, PACKAGE,
        URL, KEY, VALUE, MODE, QUERY, TEXT, DIRECTION, WHEN, SCOPE, NOTE,
    }

    data class Field(val key: FieldKey, val value: String)

    data class Data(
        val fields: List<Field>,
        val confidence: Boolean,
        /** True when a field value was cut or some arguments were not projected (long args). */
        val truncated: Boolean = false,
    ) {
        /** Deterministic digest of exactly the semantics shown to the user. */
        fun digest(): String {
            val payload = buildString {
                append(if (confidence) "confident" else "unparsed")
                append('\n')
                append(if (truncated) "truncated" else "complete")
                fields.forEach { append('\n').append(it.key.name).append('=').append(it.value) }
            }
            var h = -3750763034362895579L
            for (b in payload.toByteArray(Charsets.UTF_8)) h = (h xor (b.toLong() and 0xff)) * 1099511628211L
            return java.lang.Long.toHexString(h)
        }

        /** One-line summary for tool rows; null when there is nothing meaningful to show. */
        fun summary(): String? = fields.joinToString(" · ") { it.value }.takeIf { it.isNotBlank() }
    }

    /** One-line notification preview plus whether its semantics are complete (see [notificationPreview]). */
    data class NotificationPreview(val text: String, val truncated: Boolean)

    /**
     * One-line preview for the private (lock-screen hides it) approval notification:
     * the tool plus the same sanitized semantic fields the card shows, bounded so it never becomes
     * a data dump. Falls back to the tool name when arguments have no semantic projection.
     *
     * [NotificationPreview.truncated] is the only signal callers should read to decide whether the
     * preview still shows the complete intent: true when the semantic projection itself was cut
     * ([Data.truncated]) or when the rendered line had to be shortened here. Inspecting the text
     * for a trailing ellipsis is not a substitute — a field value can itself end with one.
     */
    fun notificationPreview(data: Data, tool: String, max: Int = 120): NotificationPreview {
        val detail = data.summary()?.takeIf { it.isNotBlank() }
        val text = InputRedactor.redact(InvisibleText.strip(if (detail == null) tool else "$tool · $detail"))
        return if (text.length <= max) NotificationPreview(text, data.truncated)
        else NotificationPreview(text.take(max - 1).trimEnd() + "…", true)
    }

    /**
     * What the card displayed (semantic projection) and the canonical args digest paired by callId.
     * Audit and exact-call experience metadata; execution-point tamper checks use
     * [ApprovalGrants.verify] with the app-computed full-args digest.
     */
    data class ConsentBinding(
        val displayedIntentDigest: String,
        val dispatchedArgsDigest: String?,
        val bindingTimestamp: Long,
        val bindingMethod: String = METHOD,
    ) {
        companion object { const val METHOD = "intent-projection+argsDigest" }
    }

    fun binding(data: Data, dispatchedArgsDigest: String?, now: Long): ConsentBinding =
        ConsentBinding(data.digest(), dispatchedArgsDigest, now)

    private fun JsonObject.s(k: String): String? = (this[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
    private fun JsonObject.b(k: String): Boolean? = (this[k] as? JsonPrimitive)?.contentOrNull?.toBooleanStrictOrNull()
    private fun JsonObject.arr(k: String): List<String> = (this[k] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.orEmpty()
    private fun String.cut(max: Int = 160) = if (length <= max) this else take(max) + "…"

    fun project(tool: String, argsJson: String?, target: ScreenTargetPolicy.Assessment? = null): Data {
        if (argsJson.isNullOrBlank()) return Data(emptyList(), confidence = false)
        val a = runCatching { RpcJson.parseToJsonElement(argsJson) as? JsonObject }.getOrNull()
            ?: return Data(emptyList(), confidence = false)
        val f = mutableListOf<Field>()
        var truncated = false
        fun add(key: FieldKey, value: String?) {
            if (value.isNullOrBlank()) return
            val clean = InvisibleText.strip(value)
            if (clean != value || clean.length > 160) truncated = true
            f += Field(key, clean.cut())
        }
        fun addAll(vararg pairs: Pair<FieldKey, String?>) = pairs.forEach { (k, v) -> add(k, v) }
        fun limited(entries: Collection<*>, max: Int) { if (entries.size > max) truncated = true }

        when {
            tool == "adb_op" -> {
                val rawOp = a.s("op")
                val op = rawOp?.let { CommandCatalog.op(it) }
                add(FieldKey.COMMAND, op?.name ?: rawOp)
                // Accept the canonical nested shape and the flat fallback the executor tolerates,
                // so the card never hides arguments that will actually run.
                val args = CommandCatalog.callArgs(a) ?: JsonObject(emptyMap())
                val used = mutableSetOf<String>()
                fun arg(k: String): String? {
                    used += k
                    return (args[k] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
                }
                when (op) {
                    CommandCatalog.Op.GETPROP -> add(FieldKey.KEY, arg("name"))
                    CommandCatalog.Op.DUMPSYS, CommandCatalog.Op.DUMPSYS_WINDOW ->
                        add(FieldKey.TARGET, listOfNotNull(arg("service"), arg("arg"), arg("filter")?.let { "filter=$it" }).joinToString(" ").takeIf { it.isNotBlank() })
                    CommandCatalog.Op.SETTINGS_GET, CommandCatalog.Op.SETTINGS_LIST,
                    CommandCatalog.Op.SETTINGS_PUT, CommandCatalog.Op.SETTINGS_DELETE -> {
                        add(FieldKey.KEY, listOfNotNull(arg("namespace"), arg("key")).joinToString(".").takeIf { it.isNotBlank() })
                        add(FieldKey.VALUE, arg("value"))
                    }
                    CommandCatalog.Op.PM_LIST -> add(FieldKey.QUERY, listOfNotNull(arg("what"), arg("arg")).joinToString(" ").takeIf { it.isNotBlank() })
                    CommandCatalog.Op.PM_PATH, CommandCatalog.Op.PM_ENABLE, CommandCatalog.Op.PM_DISABLE,
                    CommandCatalog.Op.PM_CLEAR, CommandCatalog.Op.AM_START, CommandCatalog.Op.AM_FORCE_STOP,
                    CommandCatalog.Op.APP_OPS_GET -> add(FieldKey.PACKAGE, arg("package"))
                    CommandCatalog.Op.PM_GRANT, CommandCatalog.Op.PM_REVOKE -> {
                        add(FieldKey.PACKAGE, arg("package")); add(FieldKey.VALUE, arg("permission"))
                    }
                    CommandCatalog.Op.AM_START_COMPONENT -> add(FieldKey.TARGET, arg("component"))
                    CommandCatalog.Op.APP_OPS_SET -> {
                        add(FieldKey.PACKAGE, arg("package")); add(FieldKey.VALUE, arg("mode"))
                    }
                    CommandCatalog.Op.LOGCAT_D -> add(FieldKey.QUERY, arg("filter"))
                    CommandCatalog.Op.UI_DUMP -> add(FieldKey.ACTION, "UI_DUMP")
                    CommandCatalog.Op.SCREENCAP -> add(FieldKey.ACTION, "SCREENCAP")
                    CommandCatalog.Op.INPUT_TAP -> add(FieldKey.TARGET, listOfNotNull(arg("x"), arg("y")).joinToString(",").let { if (it.isBlank()) null else "($it)" })
                    CommandCatalog.Op.INPUT_SWIPE -> add(FieldKey.TARGET,
                        listOfNotNull(arg("x1"), arg("y1"), arg("x2"), arg("y2")).joinToString(",").let { if (it.isBlank()) null else "($it)" } + arg("duration")?.let { " · $it ms" }.orEmpty())
                    CommandCatalog.Op.INPUT_TEXT -> add(FieldKey.TEXT, arg("text"))
                    CommandCatalog.Op.INPUT_KEY -> add(FieldKey.KEY, arg("key"))
                    else -> Unit
                }
                if (op?.screen == true) add(FieldKey.SCOPE, "screen")
                val rest = args.entries.filter { it.key !in used }
                limited(rest, 4)
                rest.take(4).forEach { (k, v) ->
                    add(FieldKey.NOTE, k + ": " + ((v as? JsonPrimitive)?.contentOrNull ?: v.toString().cut(80)))
                }
            }
            tool in setOf("bash", "pwsh", "shell", "adb_shell", "termux_run") -> {
                val cmd = a.s("command")
                add(FieldKey.COMMAND, cmd)
                if (cmd != null && tool != "pwsh") {
                    // Project the entire command, not its first line or first token: chained commands,
                    // pipelines, redirects and `bash -c` payloads must all appear in the displayed
                    // intent so a later edit cannot execute under the same consent digest.
                    val p = ShellSemantic.project(cmd)
                    add(FieldKey.ACTION, p.actions.joinToString(" → ").takeIf { it.isNotBlank() })
                    p.targets.take(3).forEach { add(FieldKey.TARGET, it) }
                    p.destinations.take(3).forEach { add(FieldKey.DESTINATION, it) }
                    p.assignments.take(2).forEach { add(FieldKey.NOTE, "env: $it") }
                    p.notes.take(3).forEach { add(FieldKey.NOTE, it) }
                    if (p.truncated) truncated = true
                }
                add(FieldKey.SCOPE, listOfNotNull(a.s("cwd") ?: a.s("workdir"), a.s("timeoutMs")?.let { it + "ms" }).joinToString(" · "))
            }
            tool in setOf("file_write", "write", "edit", "str_replace_editor", "file_edit") -> {
                add(FieldKey.PATH, a.s("path") ?: a.s("file_path"))
                add(FieldKey.DESTINATION, a.s("from"))
                add(FieldKey.CONTENT, a.s("content") ?: a.s("old_string") ?: a.s("old"))
                add(FieldKey.MODE, listOfNotNull(a.s("mode"), a.b("all")?.let { if (it) "all" else null }, a.b("append")?.let { if (it) "append" else null }).joinToString(" · "))
                add(FieldKey.NOTE, a.s("expr")?.let { "expr: $it" })
                add(FieldKey.NOTE, a.s("as")?.let { "as: $it" })
            }
            tool in setOf("file_delete", "file_delete_probe", "file_delete_confirm", "file_mkdir", "file_list", "file_stat", "file_read", "read", "read_image", "grep", "glob", "file_search") -> {
                add(FieldKey.PATH, a.s("path") ?: a.s("file_path") ?: a.s("paths")?.let { "[" + it + "]" })
                add(FieldKey.QUERY, a.s("pattern") ?: a.s("query"))
                add(FieldKey.MODE, a.s("recursive")?.let { if (it == "true") "recursive" else null })
                if (tool == "file_delete_confirm") add(FieldKey.TARGET, a.s("token"))
            }
            tool == "file_move" -> {
                val items = a["items"] as? JsonArray
                if (items != null) {
                    // F-19: show every row in the plan (up to the same cap the checklist accepts),
                    // so the consent digest covers all rows the engine would execute.
                    limited(items, FileMovePlan.MAX_ROWS)
                    items.take(FileMovePlan.MAX_ROWS).forEach { el ->
                        val o = el as? JsonObject ?: return@forEach
                        add(FieldKey.PATH, o.s("from"))
                        add(FieldKey.DESTINATION, o.s("to"))
                    }
                } else {
                    add(FieldKey.PATH, a.s("path") ?: a.s("paths")?.let { "[" + it + "]" })
                    add(FieldKey.DESTINATION, a.s("to") ?: a.s("dest"))
                }
                add(FieldKey.MODE, a.b("copy")?.let { if (it) "copy" else null })
            }
            tool == "archive_create" || tool == "archive_extract" -> {
                add(FieldKey.PATH, a.s("path") ?: a.s("archive") ?: a.s("paths")?.let { "[" + it + "]" })
                add(FieldKey.DESTINATION, a.s("to") ?: a.s("dest") ?: a.s("output"))
            }
            tool == "screen_tap" -> {
                add(FieldKey.TARGET, listOfNotNull(a.s("node"), a.s("text")?.let { "“" + it + "”" },
                    if (a.s("x") != null && a.s("y") != null) "(" + a.s("x") + ", " + a.s("y") + ")" else null).joinToString(" · "))
                add(FieldKey.MODE, a.s("kind"))
                add(FieldKey.SCOPE, listOfNotNull(a.s("screen"), target?.display?.let { "$it (${target.level.name.lowercase()})" }).joinToString(" · "))
            }
            tool == "screen_type" || tool == "browser_type" -> {
                add(FieldKey.TEXT, a.s("text"))
                add(FieldKey.TARGET, a.s("node") ?: a.s("id"))
                add(FieldKey.MODE, listOfNotNull(a.b("append")?.let { if (it) "append" else "replace" },
                    a.b("submit")?.let { if (it) "submit" else null }).joinToString(" · "))
                if (tool == "screen_type") add(FieldKey.SCOPE, a.s("screen"))
            }
            tool in setOf("screen_swipe", "screen_scroll", "browser_scroll") -> {
                val coords = listOfNotNull(a.s("x1"), a.s("y1"), a.s("x2"), a.s("y2"))
                add(FieldKey.DIRECTION, a.s("direction") ?: coords.takeIf { it.size == 4 }?.let { "(" + it[0] + ", " + it[1] + ") → (" + it[2] + ", " + it[3] + ")" })
                add(FieldKey.SCOPE, a.s("screen"))
            }
            tool == "screen_key" -> addAll(FieldKey.KEY to a.s("key"), FieldKey.SCOPE to a.s("screen"))
            tool == "screen_set_wheel" -> addAll(FieldKey.VALUE to a.s("value"), FieldKey.TARGET to a.s("node"), FieldKey.SCOPE to a.s("screen"))
            tool == "screen_wait" -> {
                add(FieldKey.CONTENT, a.s("text"))
                add(FieldKey.PACKAGE, a.s("package"))
                add(FieldKey.MODE, a.b("gone")?.let { if (it) "gone" else "appears" })
                add(FieldKey.SCOPE, a.s("timeoutMs")?.let { it + "ms" })
            }
            tool == "sms_send" || tool == "notification_reply" -> {
                add(FieldKey.RECIPIENT, a.s("to") ?: a.s("package") ?: a.s("key"))
                add(FieldKey.CONTENT, a.s("body") ?: a.s("text"))
            }
            tool == "notification_list" || tool == "notification_dismiss" || tool == "notification_open" -> {
                add(FieldKey.PACKAGE, a.s("package"))
                add(FieldKey.TARGET, a.s("key"))
                add(FieldKey.ACTION, a.s("action"))
            }
            tool == "clipboard_set" || tool == "app_note" -> {
                add(FieldKey.CONTENT, a.s("text"))
                add(FieldKey.ACTION, a.s("action"))
                add(FieldKey.PACKAGE, a.s("app"))
                add(FieldKey.TARGET, a.s("id"))
            }
            tool == "app_info" || tool == "app_guide" -> {
                add(FieldKey.PACKAGE, a.s("package") ?: a.s("app"))
            }
            tool in setOf("app_launch", "app_open_link", "app_send_intent", "share_to_app") -> {
                add(FieldKey.PACKAGE, a.s("package"))
                add(FieldKey.ACTION, a.s("action") ?: a.s("uri"))
                add(FieldKey.CONTENT, a.s("text"))
                add(FieldKey.PATH, a.s("paths")?.let { "[" + it + "]" })
                if (a["extras"] is JsonObject) truncated = true
            }
            tool in setOf("browser_open", "web_fetch", "browser_click") -> {
                add(FieldKey.URL, a.s("url"))
                add(FieldKey.TARGET, a.s("id"))
            }
            tool == "web_search" || tool == "contacts_search" || tool == "app_list" -> add(FieldKey.QUERY, a.s("query"))
            tool in setOf("sms_read", "call_log_read", "calendar_read") -> {
                add(FieldKey.QUERY, a.s("query") ?: a.s("from") ?: a.s("address"))
                add(FieldKey.SCOPE, a.s("limit")?.let { "limit $it" })
            }
            tool == "location_get" -> add(FieldKey.MODE, a.b("precise")?.let { if (it) "precise" else "coarse" })
            tool == "setting_put" -> {
                add(FieldKey.KEY, listOfNotNull(a.s("namespace"), a.s("key")).joinToString("."))
                add(FieldKey.VALUE, a.s("value"))
            }
            tool == "setting_get" -> {
                add(FieldKey.KEY, listOfNotNull(a.s("namespace"), a.s("key")).joinToString("."))
                add(FieldKey.QUERY, a.s("filter"))
            }
            tool in setOf("volume_set", "brightness_set", "wifi_toggle", "bluetooth_toggle", "mobile_data_toggle", "flashlight", "dnd_set", "sound_mode") -> {
                add(FieldKey.VALUE, a.s("percent")?.let { it + "%" } ?: a.s("on")?.let { if (it == "true") "on" else "off" } ?: a.s("mode"))
                add(FieldKey.SCOPE, a.s("stream"))
            }
            tool == "alarm_set" -> add(FieldKey.WHEN, a.s("hour")?.let { h -> "%02d:%02d".format(h.toIntOrNull() ?: 0, a.s("minute")?.toIntOrNull() ?: 0) })
            tool in ApprovalPolicy.AUTOMATION_WRITE_TOOLS -> {
                // Separate authorization must show what the unattended run will actually do, not a
                // truncated summary: trigger, instruction/steps and the tool whitelist.
                val rule = a["rule"] as? JsonObject
                add(FieldKey.TARGET, rule?.s("name") ?: a.s("id"))
                add(FieldKey.WHEN, rule?.get("trigger")?.toString())
                val action = rule?.get("action") as? JsonObject
                add(FieldKey.CONTENT, action?.s("prompt") ?: action?.get("steps")?.toString())
                add(FieldKey.VALUE, a.s("enabled"))
                add(FieldKey.SCOPE, (rule?.arr("allowedTools") ?: a.arr("allowedTools")).takeIf { it.isNotEmpty() }?.joinToString(", "))
                limited(rule?.entries.orEmpty(), 8)
            }
            tool == "media_control" -> add(FieldKey.ACTION, a.s("action"))
            tool == "hand_to_user" -> {
                add(FieldKey.CONTENT, a.s("reason"))
                add(FieldKey.MODE, a.s("kind"))
            }
            tool == "load_tools" -> add(FieldKey.QUERY, a.arr("names").takeIf { it.isNotEmpty() }?.joinToString(", "))
            tool == "skill" -> add(FieldKey.TARGET, a.s("name") ?: a.s("skill"))
            tool == "ask_user_question" -> add(FieldKey.CONTENT, a.s("question"))
            tool == "calendar_add" || tool == "calendar_new_event" -> addAll(FieldKey.TEXT to a.s("title"), FieldKey.WHEN to (a.s("start") ?: a.s("time")))
            tool == TaskPlan.UID -> {
                // One line per predicate: what the plan asks to run without per-call cards.
                val items = (a["items"] as? JsonArray).orEmpty()
                limited(items, TaskPlan.MAX_ITEMS)
                items.take(TaskPlan.MAX_ITEMS).forEach { e ->
                    val o = e as? JsonObject
                    val t = o?.s("tool")
                    val r = o?.s("resource")
                    if (t != null || r != null) add(FieldKey.TARGET, listOfNotNull(t, r).joinToString(" "))
                }
            }
            else -> {
                // 非内置工具（插件/MCP）：逐项列出标量字段，而不是只取第一个；超出 8 项标为未展开。
                val entries = a.entries
                limited(entries, 8)
                entries.take(8).forEach { (k, v) ->
                    val primitive = v as? JsonPrimitive
                    val value = primitive?.contentOrNull ?: v.toString().cut(80)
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
                    add(key, if (key == FieldKey.NOTE) "$k: $value" else value)
                }
            }
        }
        val unique = f.distinctBy { it.key to it.value }
        // "{}" is a successfully parsed no-argument call; non-empty args that produced no field are unparsed.
        val confidence = unique.isNotEmpty() || a.isEmpty()
        return Data(unique, confidence, truncated)
    }
}
