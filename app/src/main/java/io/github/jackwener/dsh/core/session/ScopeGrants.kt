package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.capability.tools.ProtectedPaths
import io.github.jackwener.dsh.core.capability.CommandCatalog
import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import java.util.concurrent.ConcurrentHashMap

/**
 * 审批授权范围：**工具 + 资源**。
 *
 * 资源由一次已完成调用的**参数**确定性地派生（路径所在目录、包名、URL host…），不做任何语义/词法
 * 分类，也不作为安全分类器：它只回答"用户上一次批准的是哪一类动作"。
 *  - `file_*` / `archive_*`：资源 = 目标父目录 + `/` 与 `**` 组成的通配后缀（归一化后的规范路径）；
 *  - `app_*` / `share_to_app`：`pkg:<包名>`；`browser_open`：`host:<主机名>`；
 *  - 其余（屏幕、shell、短信等，参数语义不足以收窄）：[ANY] = 工具粒度（与旧行为一致）。
 */
data class ScopeKey(val tool: String, val resource: String = ANY) {
    companion object {
        const val ANY = "*"

        /** Tools whose writes can land in shared storage; one SAF folder grant covers all of them. */
        val WRITE_TOOLS: Set<String> = setOf("file_write", "file_move", "file_mkdir", "archive_extract")

        /** 授权一个 SAF 文件夹后，同一文件夹内的写入工具视为同一意图，免重复审批。 */
        fun writeScopes(folder: String, externalRoot: String): Set<ScopeKey> {
            val norm = ProtectedPaths.normalize(folder, externalRoot).trimEnd('/')
            val resource = "$norm/**"
            return WRITE_TOOLS
                .map { ScopeKey(it, resource) }.toSet()
        }

        /** 由 `tool` 与已记录的调用参数 JSON（[SessionStore.callArguments] 的原文）派生范围。 */
        fun derive(tool: String, argsJson: String?, externalRoot: String): ScopeKey {
            val obj = argsJson?.let { runCatching { RpcJson.parseToJsonElement(it) as? JsonObject }.getOrNull() }
            return ScopeKey(tool, resourceOf(tool, obj, externalRoot))
        }

        private fun field(o: JsonObject?, k: String): String? =
            (o?.get(k) as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }

        private fun dirScope(path: String, externalRoot: String): String {
            val norm = ProtectedPaths.normalize(path, externalRoot).trimEnd('/')
            val dir = norm.substringBeforeLast('/', "")
            return (if (dir.isEmpty()) "" else dir) + "/**"
        }

        private fun resourceOf(tool: String, obj: JsonObject?, externalRoot: String): String {
            if (obj == null) return ANY
            return when (tool) {
                "file_write" -> field(obj, "path")?.let { dirScope(it, externalRoot) } ?: ANY
                "file_mkdir" -> (obj["paths"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.takeIf { p -> p.isNotBlank() } }
                    ?.map { dirScope(it, externalRoot) }?.distinct()?.singleOrNull() ?: ANY
                "archive_create" -> field(obj, "output")?.let { dirScope(it, externalRoot) } ?: ANY
                "archive_extract" -> {
                    val dest = field(obj, "dest") ?: field(obj, "archive")?.let { archive ->
                        val abs = ProtectedPaths.normalize(archive, externalRoot)
                        val slash = abs.lastIndexOf('/')
                        val name = abs.substring(slash + 1).substringBeforeLast('.')
                        (if (slash <= 0) "/$name" else abs.substring(0, slash) + "/" + name)
                    }
                    dest?.let { ProtectedPaths.normalize(it, externalRoot) + "/**" } ?: ANY
                }
                "file_move" -> (obj["items"] as? JsonArray)?.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    field(o, "to")?.let { dirScope(it, externalRoot) }
                }?.distinct()?.singleOrNull() ?: ANY
                "app_launch", "app_open_link", "app_send_intent", "share_to_app" ->
                    field(obj, "package")?.let { "pkg:$it" } ?: ANY
                "browser_open" -> field(obj, "url")?.let { url ->
                    runCatching { java.net.URI(url).host }.getOrNull()?.takeIf { it.isNotBlank() }
                }?.let { "host:${it.lowercase()}" } ?: ANY
                // Structured uid-2000 ops cover exactly one (op, args) pair: a session grant for a
                // read op must never authorize a different op or different arguments.
                "adb_op" -> {
                    val rawOp = field(obj, "op")
                    val argsObj = io.github.jackwener.dsh.core.capability.CommandCatalog.callArgs(obj)
                    if (rawOp == null || argsObj == null) ANY
                    else {
                        val op = CommandCatalog.op(rawOp)?.name ?: rawOp
                        "op:$op:" + JsonObject(argsObj.entries.sortedBy { it.key }.associate { it.key to it.value }).toString()
                    }
                }
                else -> ANY
            }
        }
    }
}

/**
 * 会话范围授权表（纯内存、线程安全、可单测）。`sessionId → (ScopeKey → Grant)`。
 *
 * 语义（验收 §8 #1）：同 scope 免审、跨 scope 必弹、TTL 过期恢复弹卡、撤销立即生效。
 *  - 授权只由用户显式"始终允许"发放（dangerous 工具由调用方排除）；
 *  - TTL 默认 30 分钟，到期在查询/列举时惰性清理；
 *  - [revokeUnder] 供 SAF 根撤销时扫掉落在该根下的路径授权（跨所有会话）。
 */
class ScopeGrants(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val now: () -> Long = System::currentTimeMillis,
) {
    data class Grant(val scope: ScopeKey, val grantedAt: Long, val expiresAt: Long) {
        fun expired(at: Long): Boolean = at >= expiresAt
    }

    private val grants = ConcurrentHashMap<String, ConcurrentHashMap<ScopeKey, Grant>>()

    /** 发放/续期一个范围；同一 scope 覆盖为新的到期时间。 */
    fun grant(sessionId: String, scope: ScopeKey): Grant {
        val at = now()
        val g = Grant(scope, at, at + ttlMs)
        grants.computeIfAbsent(sessionId) { ConcurrentHashMap() }[scope] = g
        return g
    }

    /** 命中仍有效的授权；同工具更宽的 [ScopeKey.ANY] 授权也覆盖具体资源（只为兼容 screen/shell 类）。 */
    fun allows(sessionId: String, scope: ScopeKey): Grant? {
        val m = grants[sessionId] ?: return null
        val at = now()
        val candidates = buildList {
            m[scope]?.let { add(it) }
            // ANY still covers every resource of that tool.
            if (scope.resource != ScopeKey.ANY) m[ScopeKey(scope.tool, ScopeKey.ANY)]?.let { add(it) }
            // A granted folder also covers writes in its deeper subfolders.
            if (scope.resource.endsWith("/**")) {
                m.values.filter { candidate ->
                    candidate.scope.tool == scope.tool &&
                    candidate.scope.resource.endsWith("/**") &&
                    isUnder(scope.resource, candidate.scope.resource.removeSuffix("/**"))
                }.forEach { add(it) }
            }
        }
        candidates.firstOrNull { !it.expired(at) }?.let { return it }
        candidates.forEach { if (it.expired(at)) m.remove(it.scope, it) }
        return null
    }

    /** 撤销单个 scope。 */
    fun revoke(sessionId: String, scope: ScopeKey): Boolean = grants[sessionId]?.remove(scope) != null

    /** 撤销整个会话。 */
    fun revokeSession(sessionId: String): Int = grants.remove(sessionId)?.size ?: 0

    /** 当前仍有效的授权（清理过期），按发放时间排序。 */
    fun active(sessionId: String): List<Grant> {
        val m = grants[sessionId] ?: return emptyList()
        val at = now()
        m.entries.removeIf { it.value.expired(at) }
        return m.values.sortedBy { it.grantedAt }
    }

    /** 删除资源路径落在 [rootPath] 之下的所有授权（跨所有会话）；返回删除条数。 */
    fun revokeUnder(rootPath: String): Int {
        var removed = 0
        for (m in grants.values) {
            val iterator = m.entries.iterator()
            while (iterator.hasNext()) {
                val resource = iterator.next().value.scope.resource
                if (isUnder(resource, rootPath)) { iterator.remove(); removed++ }
            }
        }
        return removed
    }

    /** 测试/诊断：所有会话的条目数。 */
    fun size(): Int = grants.values.sumOf { it.size }

    companion object {
        const val DEFAULT_TTL_MS: Long = 30 * 60_000L

        /** `resource`（`<dir>/` 加 `**`）是否落在 SAF 根 [rootPath] 内（边界分隔、大小写不敏感）。 */
        fun isUnder(resource: String, rootPath: String): Boolean {
            if (!resource.endsWith("/**")) return false
            val dir = resource.removeSuffix("/**").trimEnd('/')
            val root = rootPath.trimEnd('/')
            return dir.equals(root, ignoreCase = true) || dir.startsWith("$root/", ignoreCase = true)
        }
    }
}
