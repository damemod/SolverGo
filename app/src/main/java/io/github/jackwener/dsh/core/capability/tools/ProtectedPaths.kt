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
    internal val ALIASES = listOf(
        "/mnt/sdcard" to "/storage/emulated/0",
        "/storage/self/primary" to "/storage/emulated/0",
        "/sdcard" to "/storage/emulated/0",
    )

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
        for ((from, to) in ALIASES) {
            when {
                joined.equals(from, ignoreCase = true) -> { joined = to; break }
                joined.startsWith("$from/", ignoreCase = true) -> { joined = to + joined.substring(from.length); break }
            }
        }
        return joined
    }
}
