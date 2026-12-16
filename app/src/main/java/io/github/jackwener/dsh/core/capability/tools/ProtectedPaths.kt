package io.github.jackwener.dsh.core.capability.tools

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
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

    /**
     * 字符串数组参数解析，必须与 [io.github.jackwener.dsh.core.capability.strs] 同源：接受单个非空
     * 字符串，并从数组里保留有效原语、跳过非原语值。工具体用 strs() 读取路径，门控若只认 JsonArray，
     * 单字符串 `paths="..."` 或混入 `{}` 的畸形数组都会绕过门控——两者解析规则不一致即是安全绕过。
     */
    private fun JsonObject.ss(name: String): List<String> = when (val v = this[name]) {
        is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
        is JsonPrimitive -> listOfNotNull(v.contentOrNull?.takeIf { it.isNotEmpty() })
        else -> emptyList()
    }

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
     * [path] 是否是某个保护根的**祖先**（保护根位于 [path] 的子树内）。
     *
     * 对整棵子树操作的工具（归档/移动/删除/统计）必须用它：传入 `Work/` 而保护根是
     * `Work/private/` 时，[isProtected] 对 `Work/` 返回 false，但打包/删除 `Work/` 会连带
     * 触及 `Work/private/`。命中时返回被包含的保护根（供错误信息），否则 null。
     */
    fun containsProtected(path: String, normalizedRoots: List<String>, externalRoot: String): String? {
        if (normalizedRoots.isEmpty()) return null
        val n = normalize(path, externalRoot).lowercase()
        if (n == "/") return null // 根不是任何保护根的有意义祖先（resolve 本就拒绝 "/"）
        return normalizedRoots.firstNotNullOfOrNull { r0 ->
            val r = normalize(r0, externalRoot).lowercase()
            if (r.startsWith("$n/")) r0 else null
        }
    }

    /**
     * shell 视图把 [toPath] 当目录时的实际落点（= ShellFiles.move 的 dst：named + src.name）。
     * App 视图在 Android 11+ 看不到 Android/data|obb 下的目录，其 isDirectory 会是 false；
     * shell 视图重新判定后可能追加 [fromName]。file_move 的保护检查若只信 App 视图算出的
     * finalTo，就会漏掉这个落点——把本函数的结果也过一遍 isProtected 才能封住两视图分歧。
     */
    fun shellMoveChild(toPath: String, fromName: String, externalRoot: String): String =
        normalize(toPath, externalRoot).trimEnd('/') + "/" + fromName

    /**
     * 子树操作里需要做"祖先判定"的输入路径：这些路径指向的整棵子树会被打包/删除/统计/移走，
     * 传入保护目录的父目录即可绕过逐项过滤。
     * - archive_create / file_delete_* / file_stat：paths 是整棵被操作的子树；
     * - file_move：**只取 from**（会被整棵移走），刻意不取 to——`to=/sdcard/` 是所有保护根的
     *   祖先，对它做祖先判定会误拒"移动到存储根"这一合法操作；改写后的最终目标在工具体内判定。
     * - archive_extract 不在表内：它对每个 zip 条目逐项 isProtected（见 FileTools），对 dest
     *   做祖先判定会误拒所有解压到 /sdcard 的正常操作。
     * 列举/读取类工具靠工具体内的逐项过滤，不在此列（否则"列 /sdcard 根目录"会被整拒）。
     */
    fun ancestorTargetsOf(tool: String, args: JsonObject): List<String> = runCatching {
        fun JsonObject.s(name: String) = this[name]?.jsonPrimitive?.contentOrNull
        when (tool) {
            "archive_create", "file_delete_probe", "file_delete_confirm", "file_stat" -> args.ss("paths")
            "file_move" -> (args["items"] as? JsonArray)?.flatMap { el ->
                (el as? JsonObject)?.let { listOfNotNull(it.s("from")) } ?: emptyList()
            } ?: emptyList()
            else -> emptyList()
        }
    }.getOrDefault(emptyList())

    /**
     * 从一次 file_* 调用的实参里提取所有待判定路径（供 CapabilityHub 公共入口兜底门使用）。
     * 字段与 FileTools 的真实参数名一一对应；未知工具返回空表（不误伤）。
     */
    fun targetsOf(tool: String, args: JsonObject): List<String> = runCatching {
        fun JsonObject.s(name: String) = this[name]?.jsonPrimitive?.contentOrNull
        when (tool) {
            "file_read", "file_list", "file_write" -> listOfNotNull(args.s("path"))
            "file_search" -> listOfNotNull(args.s("dir"))
            "file_stat", "file_mkdir", "file_delete_probe", "file_delete_confirm" -> args.ss("paths")
            // share_to_app 直接用 canonicalFile 取文件、不走 FileTools.resolve()，必须在此纳入门控，
            // 否则可把受保护文件通过 FileProvider + FLAG_GRANT_READ_URI_PERMISSION 授予目标应用。
            "share_to_app" -> args.ss("paths")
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
