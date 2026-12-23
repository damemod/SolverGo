package io.github.jackwener.dsh.core.capability

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull

/**
 * 结构化命令构造器：把有限的操作枚举与类型化参数映射为固定 argv，
 * 取代自由字符串命令。屏幕动作（input/screencap/uiautomator）刻意不在清单内，
 * 仍由 screen 域独占；自由命令走 adb_shell/bash/termux_run 按需通道。
 * 纯函数、无 Android 依赖，JVM 可测。
 */
object CommandCatalog {
    enum class Op(val argv: List<String>, val params: List<String>) {
        GETPROP(listOf("getprop"), listOf("name")),
        DUMPSYS_WINDOW(listOf("dumpsys", "window"), listOf("arg")),
        SETTINGS_GET(listOf("settings", "get"), listOf("namespace", "key")),
        SETTINGS_LIST(listOf("settings", "list"), listOf("namespace")),
        SETTINGS_PUT(listOf("settings", "put"), listOf("namespace", "key", "value")),
        PM_LIST(listOf("pm", "list"), listOf("what")),
        PM_PATH(listOf("pm", "path"), listOf("package")),
        PM_ENABLE(listOf("pm", "enable"), listOf("package")),
        PM_DISABLE(listOf("pm", "disable"), listOf("package")),
        AM_START(listOf("am", "start"), listOf("package")),
        AM_FORCE_STOP(listOf("am", "force-stop"), listOf("package")),
        APP_OPS_GET(listOf("appops", "get"), listOf("package")),
        APP_OPS_SET(listOf("appops", "set"), listOf("package", "mode")),
        LOGCAT_D(listOf("logcat", "-d"), listOf("filter")),
    }

    private val NAMESPACE = Regex("^(system|secure|global)$")
    private val KEY = Regex("^[A-Za-z0-9_./-]{1,128}$")
    private val PACKAGE = Regex("^[A-Za-z0-9_][A-Za-z0-9_.:-]{0,127}$")
    private val PM_WHAT = Regex("^(packages|permissions|features|users)$")
    private val VALUE = Regex("^[A-Za-z0-9_./:@=+-]{1,256}$")
    private val APP_OPS_MODE = Regex("^(allow|deny|ignore|default)$")
    private val DUMPSYS_ARG = Regex("^[A-Za-z0-9_.,:=/-]{1,64}$")
    private val LOGCAT_FILTER = Regex("^[A-Za-z0-9_][A-Za-z0-9_.:-]{0,63}$")

    /** Parameters that may be omitted; all other [Op.params] are required. */
    private val OPTIONAL = setOf("arg", "filter")

    fun op(name: String): Op? = runCatching { Op.valueOf(name.uppercase()) }.getOrNull()

    /** Builds a validated argv; throws [InvalidArgsException] on unknown op, missing/invalid or unsafe parameter. */
    fun build(opName: String, args: JsonObject): List<String> {
        val op = op(opName) ?: throw InvalidArgsException("unknown op $opName")
        val values = op.params.associateWith { k ->
            (args[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull?.takeIf { it.isNotEmpty() }
                ?: if (k in OPTIONAL) null
                else throw InvalidArgsException("missing '$k' for op ${op.name}")
        }.filterValues { it != null }.mapValues { it.value!! }
        // No shell metacharacters, control characters or whitespace in any argument.
        values.forEach { (k, v) ->
            if (v.any { it.isISOControl() || it.isWhitespace() || it in "'\"`$\\|;&<>()*?[]{}" })
                throw InvalidArgsException("unsafe character in $k")
        }
        fun check(k: String, regex: Regex) {
            val v = values[k] ?: return
            if (!regex.matches(v)) throw InvalidArgsException("invalid $k")
        }
        when (op) {
            Op.GETPROP -> check("name", KEY)
            Op.SETTINGS_GET -> { check("namespace", NAMESPACE); check("key", KEY) }
            Op.SETTINGS_LIST -> check("namespace", NAMESPACE)
            Op.SETTINGS_PUT -> { check("namespace", NAMESPACE); check("key", KEY); check("value", VALUE) }
            Op.PM_LIST -> check("what", PM_WHAT)
            Op.PM_PATH, Op.PM_ENABLE, Op.PM_DISABLE, Op.AM_START, Op.AM_FORCE_STOP, Op.APP_OPS_GET -> check("package", PACKAGE)
            Op.APP_OPS_SET -> { check("package", PACKAGE); check("mode", APP_OPS_MODE) }
            Op.DUMPSYS_WINDOW -> check("arg", DUMPSYS_ARG)
            Op.LOGCAT_D -> check("filter", LOGCAT_FILTER)
        }
        val tail = when (op) {
            Op.DUMPSYS_WINDOW -> values["arg"]?.let { listOf(it) }.orEmpty()
            Op.LOGCAT_D -> values["filter"]?.let { listOf("-s", it) }.orEmpty()
            else -> op.params.map { values.getValue(it) }
        }
        return op.argv + tail
    }

    /** Quotes argv for the ADB channel (adbd invokes its shell); safe single-quote escaping. */
    fun quoteArgv(argv: List<String>): String = argv.joinToString(" ") { arg ->
        if (arg.isEmpty()) "''" else "'" + arg.replace("'", "'\\''") + "'"
    }
}