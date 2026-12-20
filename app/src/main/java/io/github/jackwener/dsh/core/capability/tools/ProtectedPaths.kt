package io.github.jackwener.dsh.core.capability.tools

/**
 * 路径规范化（纯逻辑，无 Android 依赖，JVM 可单测）。
 *
 * SAF 白名单注册表（[SafRootRegistry]）用它把所有路径归一到规范绝对路径后再判定：别名归一
 * （/sdcard ↔ /storage/emulated/0 ↔ /storage/self/primary ↔ /mnt/sdcard）、消除 `.` / `..`、
 * 大小写保留（比较处统一 lowercase）。
 *
 * 注意：这里只做路径规范化。隐私目录黑名单已移除，SAF 白名单是可达范围的唯一事实源。
 */
object ProtectedPaths {
    /**
     * 存储别名统一归到「本进程所在用户」的共享存储根：多用户/分身（如 user 11）下
     * 外部存储是 /storage/emulated/11，硬编码 /storage/emulated/0 会把它错算成主用户路径。
     */
    private fun primaryOf(externalRoot: String): String {
        val r = externalRoot.trimEnd('/')
        val m = Regex("^/storage/emulated/\\d+$").matches(r)
        return if (m) r else "/storage/emulated/0"
    }

    internal fun aliases(externalRoot: String): List<Pair<String, String>> {
        val primary = primaryOf(externalRoot)
        return listOf(
            "/mnt/sdcard" to primary,
            "/storage/self/primary" to primary,
            "/sdcard" to primary,
        )
    }

    /** 归一到一个规范绝对路径：绝对路径原样，相对路径拼 [externalRoot]，折叠 `.`/`..`，再折叠存储别名。 */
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
        for ((from, to) in aliases(externalRoot)) {
            when {
                joined.equals(from, ignoreCase = true) -> { joined = to; break }
                joined.startsWith("$from/", ignoreCase = true) -> { joined = to + joined.substring(from.length); break }
            }
        }
        return joined
    }
}
