package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 源码结构守卫：App 侧审批判定不得从 [SessionStore] 外泄。
 *
 * 判定本身只有一个私有方法（approve），但它的调用方是有意保留的多个合法路径：本地引擎与 SSH
 * 引擎都经 onServerRequest 进入，会话卡片与通知按钮都经 answerApproval 回答。因此这里守卫的
 * 不变量是「判定逻辑不在别处重新实现」，而不是「只有一个调用方」。
 *
 * 以下四类写法只允许出现在 SessionStore.kt：
 *  1. `approve(p:` —— 私有判定方法。
 *  2. `approvals[...]?.complete(` —— 兑现审批 deferred；在别处兑现等于绕过 preset / risk / outward
 *     判定，让调用未经决策就通过。
 *  3. `"approval/request"` —— RPC 方法名；在别处处理等于另开一条判定链。
 *  4. `sessionGrants...add(` —— 持久化会话授权；在别处写入等于在一个没有用户决策记录的地方
 *     静默发放「本会话始终允许」。
 *
 * 整行注释跳过，避免说明文字里的示例造成误判；命中即报 file:line。
 */
class ApprovalSingleEntryTest {
    private val repoRoot: File by lazy {
        var dir = File(".").absoluteFile
        while (dir.parentFile != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        dir
    }

    private val sources: List<Pair<String, String>> by lazy {
        val root = File(repoRoot, "app/src/main/java")
        assertTrue("source root missing: ${root.absolutePath}", root.isDirectory)
        root.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(repoRoot).invariantSeparatorsPath to it.readText(Charsets.UTF_8) }
            .toList()
    }

    private fun violations(pattern: Regex, allowedFile: String): List<String> {
        val found = mutableListOf<String>()
        for ((path, text) in sources) {
            if (path == allowedFile) continue
            var inBlock = false // 逐行剥离注释，保留行号，命中时报出的 file:line 才准确。
            text.lineSequence().forEachIndexed { index, raw ->
                var line = raw
                if (inBlock) {
                    val end = line.indexOf("*/")
                    if (end < 0) return@forEachIndexed
                    line = line.substring(end + 2)
                    inBlock = false
                }
                val blockStart = line.indexOf("/*")
                val lineStart = line.indexOf("//")
                if (blockStart >= 0) {
                    if (lineStart < 0 || blockStart < lineStart) {
                        line = line.substring(0, blockStart)
                        inBlock = true
                    }
                }
                val code = if (lineStart >= 0 && (blockStart < 0 || lineStart < blockStart)) line.substring(0, lineStart) else line
                if (pattern.containsMatchIn(code)) found += "$path:${index + 1}: ${raw.trim()}"
            }
        }
        return found
    }

    private fun assertOnlyInStore(pattern: Regex, message: String) {
        val store = "app/src/main/java/io/github/jackwener/dsh/core/session/SessionStore.kt"
        val found = violations(pattern, store)
        assertTrue("$message\n${found.joinToString("\n")}", found.isEmpty())
    }

    @Test fun `sources are found`() {
        assertTrue("no kotlin sources scanned", sources.isNotEmpty())
        assertTrue("SessionStore not in scan", sources.any { it.first.endsWith("core/session/SessionStore.kt") })
    }

    @Test fun `only the store decides approval`() =
        assertOnlyInStore(Regex("""\bapprove\s*\(\s*p\s*:"""), "approval decision leaked outside SessionStore")

    @Test fun `only the store completes approvals`() =
        assertOnlyInStore(Regex("""\bapprovals\s*\[[^\]]+\]\s*\?\.complete\("""), "approval deferred completed outside SessionStore")

    @Test fun `only the store routes the approval request`() =
        assertOnlyInStore(Regex("\"approval/request\""), "approval/request routed outside SessionStore")

    @Test fun `only the store grants session approvals`() =
        assertOnlyInStore(Regex("""\bsessionGrants\b[^=\n]*\.add\s*\("""), "session grant written outside SessionStore")
}
