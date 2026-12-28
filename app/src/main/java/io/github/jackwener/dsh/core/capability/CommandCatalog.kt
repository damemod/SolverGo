package io.github.jackwener.dsh.core.capability

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * 结构化命令构造器：把有限的操作枚举与类型化参数映射为固定 argv，
 * 取代自由字符串命令。屏幕动作以结构化 UI_DUMP/INPUT_TAP/INPUT_SWIPE/INPUT_KEY/SCREENCAP
 * 提供，但与 screen_* 共用同一套屏幕隐私、焦点、审批与回读守卫（SystemTools/CommandCatalog）。
 * 自由命令仍走 adb_shell/bash/termux_run 按需通道。
 * 纯函数、无 Android 依赖，JVM 可测。
 */
object CommandCatalog {
    enum class Op(
        val argv: List<String>,
        val params: List<String>,
        /** Read-only operations never need a write confirmation and are allowed in read-only mode. */
        val readOnly: Boolean = false,
        /** High-impact writes require a per-call decision (no preset auto-allow, merge or session grant). */
        val highImpact: Boolean = false,
        /** Destructive operations are treated as dangerous even in the full preset. */
        val dangerous: Boolean = false,
        /** Operates on the screen: shares ScreenPrivacy, focus/self-window and untrusted guards. */
        val screen: Boolean = false,
        /** A coordinate action: must be decided per call (never a session grant). */
        val once: Boolean = false,
    ) {
        GETPROP(listOf("getprop"), listOf("name"), readOnly = true),
        DUMPSYS(listOf("dumpsys"), listOf("service", "arg", "filter"), readOnly = true),
        DUMPSYS_WINDOW(listOf("dumpsys", "window"), listOf("arg", "filter"), readOnly = true),
        SETTINGS_GET(listOf("settings", "get"), listOf("namespace", "key"), readOnly = true),
        SETTINGS_LIST(listOf("settings", "list"), listOf("namespace"), readOnly = true),
        SETTINGS_PUT(listOf("settings", "put"), listOf("namespace", "key", "value"), highImpact = true),
        SETTINGS_DELETE(listOf("settings", "delete"), listOf("namespace", "key"), highImpact = true),
        PM_LIST(listOf("pm", "list"), listOf("what", "arg"), readOnly = true),
        PM_PATH(listOf("pm", "path"), listOf("package"), readOnly = true),
        PM_GRANT(listOf("pm", "grant"), listOf("package", "permission"), highImpact = true),
        PM_REVOKE(listOf("pm", "revoke"), listOf("package", "permission"), highImpact = true),
        PM_ENABLE(listOf("pm", "enable"), listOf("package"), highImpact = true),
        PM_DISABLE(listOf("pm", "disable"), listOf("package"), highImpact = true),
        PM_CLEAR(listOf("pm", "clear"), listOf("package"), highImpact = true, dangerous = true),
        /** Fixed `am start <package>` can only launch the default activity, equivalent to app_launch. */
        AM_START(listOf("am", "start"), listOf("package")),
        AM_START_COMPONENT(listOf("am", "start", "-n"), listOf("component"), highImpact = true),
        AM_FORCE_STOP(listOf("am", "force-stop"), listOf("package"), highImpact = true),
        APP_OPS_GET(listOf("appops", "get"), listOf("package"), readOnly = true),
        APP_OPS_SET(listOf("appops", "set"), listOf("package", "mode"), highImpact = true),
        WM_SIZE(listOf("wm", "size"), emptyList(), readOnly = true),
        WM_DENSITY(listOf("wm", "density"), emptyList(), readOnly = true),
        LOGCAT_D(listOf("logcat", "-d"), listOf("filter"), readOnly = true),
        /** Main-display hierarchy; the app runs uiautomator + cat with fixed argv and returns XML. */
        UI_DUMP(listOf("uiautomator", "dump", "--compressed", "/data/local/tmp/dsh_ui.xml"), emptyList(), readOnly = true, screen = true),
        /** Main-display screenshot; the app captures and redacts it like screen_capture. */
        SCREENCAP(listOf("screencap", "-p"), emptyList(), readOnly = true, screen = true),
        INPUT_TAP(listOf("input", "tap"), listOf("x", "y"), screen = true, once = true),
        INPUT_SWIPE(listOf("input", "swipe"), listOf("x1", "y1", "x2", "y2", "duration"), screen = true, once = true),
        INPUT_TEXT(listOf("input", "text"), listOf("text"), screen = true, once = true),
        INPUT_KEY(listOf("input", "keyevent"), listOf("key"), screen = true),
    }

    private val NAMESPACE = Regex("^(system|secure|global)$")
    private val KEY = Regex("^[A-Za-z0-9_./-]{1,128}$")
    private val PACKAGE = Regex("^[A-Za-z0-9_][A-Za-z0-9_.:-]{0,127}$")
    private val PERMISSION = Regex("^[A-Za-z0-9_][A-Za-z0-9_.]{0,127}$")
    private val COMPONENT = Regex("^[A-Za-z0-9_][A-Za-z0-9_.]*/[A-Za-z0-9_.$]+$")
    private val PM_WHAT = Regex("^(packages|permissions|features|users)$")
    private val VALUE = Regex("^[A-Za-z0-9_./:@=+-]{1,256}$")
    private val APP_OPS_MODE = Regex("^(allow|deny|ignore|default)$")
    private val DUMPSYS_SERVICE = Regex("^[A-Za-z0-9_][A-Za-z0-9_.:-]{0,63}$")
    private val DUMPSYS_ARG = Regex("^[A-Za-z0-9_.,:=/-]{1,64}$")
    /** Optional post-filter tokens for dumpsys output: literal substrings joined by `|`. */
    private val DUMPSYS_FILTER = Regex("^[A-Za-z0-9_.,:=/-]{1,64}(\\|[A-Za-z0-9_.,:=/-]{1,64}){0,7}$")
    private val LOGCAT_FILTER = Regex("^[A-Za-z0-9_][A-Za-z0-9_.:-]{0,63}$")

    /** Parameters that may be omitted; all other [Op.params] are required. */
    private val OPTIONAL = setOf("arg", "filter", "duration", "name")
    private val COORD = Regex("^[0-9]{1,5}$")
    private val KEY_EVENT = Regex("^(KEYCODE_[A-Z0-9_]{1,40}|[0-9]{1,3})$")
    private val TEXT_ARG = Regex("^[ -~]{1,500}$")
    private val PM_ARG = Regex("^-[A-Za-z0-9-]{1,16}$")
    private val CALL_META = setOf("op", "args", "timeout_s")

    fun op(name: String): Op? = runCatching { Op.valueOf(name.uppercase()) }.getOrNull()

    /**
     * The parameters of one `adb_op` call. The canonical form is `{op, args: {...}}`; a flat call
     * (`{op, name: ...}`) is accepted for resilience because models occasionally flatten it, but
     * [isNestedArgs] is false for it so it can never receive a session grant (its scope could not be
     * derived from the approval unit). Returns null when both forms are present (ambiguous).
     */
    fun callArgs(call: JsonObject): JsonObject? {
        val nested = call["args"] as? JsonObject
        val flat = call.filterKeys { it !in CALL_META }
        if (nested != null && flat.isNotEmpty()) return null
        if (nested != null) return nested
        return flat.takeIf { it.isNotEmpty() }?.let { JsonObject(it) }
    }

    /** True only for the canonical nested shape; flat calls never narrow a session grant. */
    fun isNestedArgs(call: JsonObject): Boolean = call["args"] is JsonObject

    /** True when this adb_op call is one of the structured screen ops. */
    fun screenOp(call: JsonObject): Boolean {
        val name = (call["op"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull ?: return false
        return op(name)?.screen == true
    }

    /** Builds a validated argv; throws [InvalidArgsException] on unknown op, missing/invalid or unsafe parameter. */
    fun build(opName: String, args: JsonObject): List<String> {
        val op = op(opName) ?: throw InvalidArgsException("unknown op $opName")
        val unknown = args.keys.filter { it !in op.params }
        if (unknown.isNotEmpty()) throw InvalidArgsException("unknown parameter ${unknown.joinToString()} for op ${op.name}; expected ${op.params.joinToString("/")}")
        // Post-filters are applied to the output in Kotlin and never enter argv, so their `|` separator
        // is not a shell metacharacter here; keep them out of the argv parameter map.
        val argvParams = when (op) {
            Op.DUMPSYS, Op.DUMPSYS_WINDOW -> op.params.filter { it != "filter" }
            else -> op.params
        }
        val filter = (args["filter"] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
        if (filter != null && !DUMPSYS_FILTER.matches(filter)) throw InvalidArgsException("invalid filter")
        val values = argvParams.associateWith { k ->
            (args[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
                ?: if (k in OPTIONAL) null
                else throw InvalidArgsException("missing '$k' for op ${op.name}")
        }.filterValues { it != null }.mapValues { it.value!! }
        // No shell metacharacters, control characters or whitespace in any argument.
        values.forEach { (k, v) ->
            val textArg = op == Op.INPUT_TEXT && k == "text"
            if (!textArg && v.any { it.isISOControl() || it.isWhitespace() || it in "'\"`$\\|;&<>()*?[]{}" })
                throw InvalidArgsException("unsafe character in $k")
        }
        fun check(k: String, regex: Regex) {
            val v = values[k] ?: return
            if (!regex.matches(v)) throw InvalidArgsException("invalid $k")
        }
        // A read-only query must not accept option flags that turn it into a write
        // (e.g. `dumpsys batterystats --reset`); flags are never part of the read-only contract.
        if ((op == Op.DUMPSYS || op == Op.DUMPSYS_WINDOW) && values["arg"]?.startsWith("-") == true) {
            throw InvalidArgsException("read-only dumpsys ops accept no option flags")
        }
        when (op) {
            Op.GETPROP -> check("name", KEY)
            Op.DUMPSYS -> { check("service", DUMPSYS_SERVICE); check("arg", DUMPSYS_ARG) }
            Op.DUMPSYS_WINDOW -> check("arg", DUMPSYS_ARG)
            Op.SETTINGS_GET, Op.SETTINGS_DELETE -> { check("namespace", NAMESPACE); check("key", KEY) }
            Op.SETTINGS_LIST -> check("namespace", NAMESPACE)
            Op.SETTINGS_PUT -> { check("namespace", NAMESPACE); check("key", KEY); check("value", VALUE) }
            Op.PM_PATH, Op.PM_ENABLE, Op.PM_DISABLE, Op.PM_CLEAR, Op.AM_START, Op.AM_FORCE_STOP, Op.APP_OPS_GET -> check("package", PACKAGE)
            Op.PM_GRANT, Op.PM_REVOKE -> { check("package", PACKAGE); check("permission", PERMISSION) }
            Op.AM_START_COMPONENT -> check("component", COMPONENT)
            Op.APP_OPS_SET -> { check("package", PACKAGE); check("mode", APP_OPS_MODE) }
            Op.WM_SIZE, Op.WM_DENSITY -> Unit
            Op.LOGCAT_D -> check("filter", LOGCAT_FILTER)
            Op.UI_DUMP, Op.SCREENCAP -> Unit
            Op.INPUT_TAP -> { check("x", COORD); check("y", COORD) }
            Op.INPUT_SWIPE -> { check("x1", COORD); check("y1", COORD); check("x2", COORD); check("y2", COORD); check("duration", COORD) }
            Op.INPUT_TEXT -> check("text", TEXT_ARG)
            Op.INPUT_KEY -> check("key", KEY_EVENT)
            Op.PM_LIST -> { check("what", PM_WHAT); check("arg", PM_ARG) }
        }
        val tail = when (op) {
            Op.DUMPSYS -> listOfNotNull(values["service"], values["arg"])
            Op.DUMPSYS_WINDOW -> values["arg"]?.let { listOf(it) }.orEmpty()
            Op.LOGCAT_D -> values["filter"]?.let { listOf("-s", it) }.orEmpty()
            Op.WM_SIZE, Op.WM_DENSITY -> emptyList()
            Op.UI_DUMP, Op.SCREENCAP -> emptyList()
            Op.INPUT_TAP -> listOf(values.getValue("x"), values.getValue("y"))
            Op.INPUT_SWIPE -> listOf(values.getValue("x1"), values.getValue("y1"), values.getValue("x2"), values.getValue("y2")) +
                values["duration"]?.let { listOf(it) }.orEmpty()
            Op.INPUT_TEXT -> listOf(values.getValue("text").replace(" ", "%s"))
            Op.INPUT_KEY -> listOf(values.getValue("key"))
            Op.GETPROP -> values["name"]?.let { listOf(it) }.orEmpty()
            Op.PM_LIST -> listOf(values.getValue("what")) + values["arg"]?.let { listOf(it) }.orEmpty()
            else -> op.params.map { values.getValue(it) }
        }
        return op.argv + tail
    }

    /** Quotes argv for the ADB channel (adbd invokes its shell); safe single-quote escaping. */
    fun quoteArgv(argv: List<String>): String = argv.joinToString(" ") { arg ->
        if (arg.isEmpty()) "''" else "'" + arg.replace("'", "'\\''") + "'"
    }
}
