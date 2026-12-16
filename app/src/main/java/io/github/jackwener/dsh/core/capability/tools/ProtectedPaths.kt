package io.github.jackwener.dsh.core.capability.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive

/**
 * 受保护路径门（批次1，纯逻辑，无 Android 依赖，JVM 可单测）。
 *
 * 用户隐私目录黑名单：命中即拒读拒写，且不因"危险卡可批准"而放行——路径一旦在清单里，
 * file_* 结构化工具直接拒绝，不给用户确认弹卡的机会。别名归一（/sdcard ↔ /storage/emulated/0
 * ↔ /storage/self/primary ↔ /mnt/sdcard）、消除 `.`/`..`、大小写不敏感、前缀 + 边界分隔符
 * （`/sdcard/DCIM` 命中自身与子项，不命中 `/sdcard/DCIMX`）。
 *
 * 天花板（诚实标注）：全 shell 可授权，本门只覆盖 file_* 结构化工具与引擎侧 read/write/edit/glob/grep，
 * adb_shell / termux_run / 引擎 bash 可绕过——不构成硬隔离，仅是可观测的 App 逻辑边界。
 */
object ProtectedPaths {
    /**
     * 默认清单（相对共享存储根），**不含 Download**（避免误伤日常下载；用户可后续自行加入）。
     * SettingsRepository 在键缺失时用它作升级后的默认保护。
     */
    val DEFAULT: List<String> = listOf("DCIM", "Pictures", "Movies", "Android/media", ".thumbnails", ".trash")

    internal val ALIASES = listOf(
        "/mnt/sdcard" to "/storage/emulated/0",
        "/storage/self/primary" to "/storage/emulated/0",
        "/sdcard" to "/storage/emulated/0",
    )

    /**
     * 归一到一个规范绝对路径（/storage/emulated/0/...）：绝对路径原样，相对路径拼 [externalRoot]，
     * 折叠 `.`/`..`（不触碰文件系统），再折叠存储别名。大小写保留，比较处统一 lowercase。
     */
    fun normalize(path: String, externalRoot: String): String {
        val combined = if (path.startsWith("/")) path else "$externalRoot/$path"
        val parts = ArrayDeque<String>()
        combined.split('/').forEach { p ->
            when (p) {
                "", "." -> {}
                ".." -> parts.removeLastOrNull()
                else -> parts.addLast(p)
            }
        }
        var joined = "/" + parts.joinToString("/")
        for ((from, to) in ALIASES) {
            when {
                joined.equals(from, ignoreCase = true) -> { joined = to; break }
                joined.startsWith("$from/", ignoreCase = true) -> { joined = to + joined.substring(from.length); break }
            }
        }
        return joined
    }

    /** 把用户配置的相对/绝对目录清单归一成规范绝对路径列表（去重、去空）。 */
    fun normalizeRoots(raw: Collection<String>, externalRoot: String): List<String> =
        raw.map { normalize(it, externalRoot) }.filter { it.length > 1 }.distinct()

    /** [path]（任意别名/相对形式）是否落在 [normalizedRoots] 内（自身或子项，边界分隔，大小写不敏感）。 */
    fun isProtected(path: String, normalizedRoots: List<String>, externalRoot: String): Boolean {
        if (normalizedRoots.isEmpty()) return false
        val n = normalize(path, externalRoot).lowercase()
        return normalizedRoots.any { r0 ->
            val r = normalize(r0, externalRoot).lowercase()
            n == r || n.startsWith("$r/")
        }
    }

    /**
     * 从一次 file_* 调用的实参里提取所有待判定路径（供 CapabilityHub 公共入口兜底门使用）。
     * 字段与 FileTools 的真实参数名一一对应；未知工具返回空表（不误伤）。
     */
    fun targetsOf(tool: String, args: JsonObject): List<String> = runCatching {
        fun JsonObject.s(name: String) = this[name]?.jsonPrimitive?.contentOrNull
        fun JsonObject.ss(name: String) = (this[name] as? JsonArray)?.mapNotNull { it.jsonPrimitive.contentOrNull } ?: emptyList()
        when (tool) {
            "file_read", "file_list", "file_write" -> listOfNotNull(args.s("path"))
            "file_search" -> listOfNotNull(args.s("dir"))
            "file_stat", "file_mkdir", "file_delete_probe", "file_delete_confirm" -> args.ss("paths")
            "archive_create" -> args.ss("paths") + listOfNotNull(args.s("output"))
            "archive_extract" -> listOfNotNull(args.s("archive"), args.s("dest"))
            "file_move" -> (args["items"] as? JsonArray)?.flatMap { el ->
                (el as? JsonObject)?.let { listOfNotNull(it.s("from"), it.s("to")) } ?: emptyList()
            } ?: emptyList()
            else -> emptyList()
        }
    }.getOrDefault(emptyList())
}

/** resolve() 命中受保护清单时抛出，由 CapabilityHub.run() 统一转成 `protected_path` 结果。 */
class ProtectedPathException(path: String) : Exception("Path is protected and cannot be accessed: $path")
