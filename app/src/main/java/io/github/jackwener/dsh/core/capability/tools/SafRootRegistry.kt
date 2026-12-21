package io.github.jackwener.dsh.core.capability.tools

import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicInteger

/**
 * SAF 白名单根注册表（纯逻辑，无 Android 依赖，JVM 可单测）。
 *
 * 与 [ProtectedPaths] 黑名单是两套不同的保证等级：黑名单是 App 逻辑边界（不在清单里即放行，
 * shell 可绕过）；本注册表是白名单——**没有登记过的根一律拒绝**。系统侧的 per-URI 授权
 * （`MANAGE_EXTERNAL_STORAGE` 移除后，未授权路径连 open 都会 `SecurityException`）是执行点，
 * 本表只记录"用户给过哪些根"并给出可解释的判定。
 *
 * 三件事：
 *  1. 注册表：[grant] 是唯一入口；[SafRoot] 记录 tree URI、映射后的规范路径、来源、理由、
 *     授予时间与过期时间（null = 长期）。临时根到期即失效，[active] 顺带清掉过期条目。
 *  2. 结构化判定：[decide] 返回 [SafDecision]；拒绝带稳定错误码（[SafDenial]），模型据此区分
 *     "请用户授权"与"放弃"，而不是收到一句含糊的失败。
 *  3. 撤销广播：[revoke] 删除根、递增 [epoch] 并通知 [onRevoke] 监听者；在途调用可对比自己
 *     开始时的 epoch 判断授权是否已被撤销。
 *
 * 天花板（诚实标注）：本表只约束 App 侧结构化文件工具（file_* / archive_*）。shell 通道
 * （`adb_shell` / `termux_run` / 引擎 bash）由用户自决，开启时其可达范围不受本表限制。
 */
class SafRootRegistry(private val externalRoot: String) {

    private val roots = ConcurrentHashMap<String, SafRoot>()
    /** URI → 该根被授权的次数（仅本次进程内累计）；用于目录快照寿命与淘汰的加权。 */
    private val grantCounts = ConcurrentHashMap<String, AtomicInteger>()
    private val listeners = CopyOnWriteArrayList<(SafRoot) -> Unit>()
    private val epochCounter = AtomicLong(0)

    /** [uri] 累计授权次数（>=1）；未登记时返回 0。 */
    fun grantCount(uri: String): Int = grantCounts[uri]?.get() ?: 0

    /** 规范路径（别名归一、折叠 `.` 和 `..`）。所有判定与映射都先走这里。 */
    fun canonical(path: String): String = ProtectedPaths.normalize(path, externalRoot)

    /**
     * 系统目录选择器里实际可选的目录：对尚不存在的子路径（file_mkdir("Download/new")）
     * 向用户请求其已存在父目录，避免选择器要求授权不存在的文件夹；已存在的目标目录仍可授权。
     * 该规则不涉及授权回调次数（回调见 SessionStore.answerStorageGrant）。
     */
    fun existingRequestPath(path: String, targetExistsAsDir: Boolean = false): String {
        val normalized = canonical(path).trimEnd('/').ifEmpty { "/" }
        if (targetExistsAsDir || normalized == "/") return normalized
        val parent = normalized.substringBeforeLast('/', "")
        return parent.ifEmpty { "/" }
    }

    /**
     * Android storage provider 对部分共享存储根拒绝授予 tree URI（尤其「下载」根：
     * Downloads 整棵根不可授权），因此对它请求 SAF 授权只会得到无效授权卡。
     * 这里在判定层直接标为不可授权，给出明确模型错误，不触发 JIT 授权卡。
     * Download 的子目录只要用户手动选择（真实的 primary:Download/sub）仍可正常授权。
     */
    fun platformUngrantable(path: String): Boolean {
        val n = canonical(path).trimEnd('/').lowercase()
        val root = externalRoot.trimEnd('/').lowercase()
        // Without an explicit user-picked subfolder grant, every path below the Downloads root
        // cannot be granted through a SAF card (Android refuses the root tree). An already-granted
        // Download/sub folder returns Allowed earlier in [decide], before this check.
        return n == "$root/download" || n == "$root/downloads" ||
            n.startsWith("$root/download/") || n.startsWith("$root/downloads/")
    }

    /**
     * 用户选中的目录（[selected]）是否覆盖本次被拒目标（[target]）；只检查路径前缀边界。
     * Downloads 根本身不可授权：若 [selected] 是 Downloads 根，一律不算覆盖其子路径。
     */
    fun selectionCovers(target: String, selected: String): Boolean {
        val t = canonical(target).trimEnd('/')
        val s = canonical(selected).trimEnd('/')
        // Downloads/Download root itself is platform-forbidden; a child folder picked by the
        // user (primary:Download/sub) is the only valid grant and still uses prefix matching.
        val rootDownload = canonical("Download").trimEnd('/').lowercase()
        if (s.lowercase() == rootDownload || s.lowercase() == "$rootDownload/".lowercase()) return false
        return s == "/" || t == s || t.startsWith("$s/")
    }

    /** 每次撤销递增；调用方在开始时取一次，动作前再比对，即可发现授权已被撤销。 */
    val epoch: Long get() = epochCounter.get()

    /**
     * 登记一个根（同一 [uri] 再次登记即替换）。[path] 可以是任意别名或相对形式，
     * 按 [ProtectedPaths.normalize] 归一成规范绝对路径后保存。
     */
    fun grant(
        uri: String,
        path: String,
        source: SafSource,
        reason: String,
        grantedAt: Long,
        expiresAt: Long? = null,
        scope: SafScope = SafScope.Global,
        sessionId: String? = null,
    ): SafRoot {
        require(uri.isNotBlank()) { "uri must not be blank" }
        val root = SafRoot(uri, ProtectedPaths.normalize(path, externalRoot), source, reason, grantedAt,
            scope = scope, sessionId = sessionId, expiresAt = expiresAt)
        roots[uri] = root
        grantCounts.computeIfAbsent(uri) { AtomicInteger(0) }.incrementAndGet()
        return root
    }

    /** Replace every root (startup load from persisted settings). Expired entries are dropped. */
    fun replaceAll(newRoots: Collection<SafRoot>, now: Long) {
        val next = newRoots.filter { !it.expired(now) }.associateBy { it.uri }
        roots.clear()
        roots.putAll(next)
        next.keys.forEach { uri -> grantCounts.computeIfAbsent(uri) { AtomicInteger(0) }.incrementAndGet() }
    }

    /**
     * 只替换 Global 根，保留 Session/Turn 内存根。落盘只存 Global，回流时用它避免把未落盘的
     * 会话私有根冲掉（否则刚授权的会话根会被旧落盘值清空）。
     */
    fun replaceGlobal(newGlobal: Collection<SafRoot>, now: Long) {
        val iterator = roots.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.scope == SafScope.Global) iterator.remove()
        }
        newGlobal.filter { r -> r.scope == SafScope.Global && !r.expired(now) }
            .forEach { r -> roots[r.uri] = r }
    }

    /** 撤销一个根；不存在返回 null。成功时递增 [epoch] 并逐个通知监听者。 */
    fun revoke(uri: String): SafRoot? {
        val removed = roots.remove(uri) ?: return null
        epochCounter.incrementAndGet()
        listeners.forEach { runCatching { it(removed) } }
        return removed
    }

    /** 注册 [listener]，返回取消注册的函数。监听者抛异常不影响撤销本身。 */
    fun onRevoke(listener: (SafRoot) -> Unit): () -> Unit {
        listeners += listener
        return { listeners.remove(listener) }
    }

    /**
     * 当前有效的根（按授予时间排序）。只过滤返回，不修改 [roots]——过期根必须留在 map 里，
     * 供 [snapshot] 交给 reconcile 分类（reconcile 用全量快照把过期短期根主动释放，绝不复活成永久根）。
     * 若在这里清理，BUG-1 会重新出现：过期根从快照消失 → 被当成"未知持久授权"补回成 Global 根。
     */
    fun active(now: Long): List<SafRoot> =
        roots.values.filter { !it.expired(now) }.sortedBy { it.grantedAt }

    /**
     * 原始快照：返回所有根（含已过期），不清理。reconcile 用它区分"过期根"与"未知根"，
     * 避免把过期短期根误当成新授权补回成永久 User 根（TTL 被绕过）。
     */
    fun snapshot(): List<SafRoot> = roots.values.toList()

    /**
     * 启动对账的分类（纯逻辑，可 JVM 单测）。给定所有根快照 + 系统持久授权集合 + 当前时间：
     * - 系统授权已无（用户清了 / provider 卸载）→ 撤销注册表条目；
     * - 过期短期根（系统授权可能还在，但 TTL 已到）→ 撤销 + 释放系统授权，绝不复活成永久根；
     * - 系统有授权但注册表完全没有 → 真正的遗留持久授权，补回为 User 根。
     */
    fun reconcilePlan(all: Collection<SafRoot>, persisted: Set<String>, now: Long): ReconcilePlan {
        // 只对 Global 根对账：Session/Turn 根不请求系统持久授权，也不会出现在 persisted 里，
        // 若参与对账会被误判为"系统授权已清除"而撤销（但它们本应由会话生命周期清理）。
        val global = all.filter { it.scope == SafScope.Global }
        val toRevoke = global.filter { it.uri !in persisted }.map { it.uri }.toSet()
        val toRelease = global.filter { it.uri in persisted && it.expired(now) }.map { it.uri }.toSet()
        val known = global.map { it.uri }.toSet()
        val toRestore = persisted.filter { it !in known }.toSet()
        return ReconcilePlan(toRevoke, toRelease, toRestore)
    }

    /** 清理某会话的 Session/Turn 根（会话删除 / turn 结束调用）。返回被清理的根。 */
    fun revokeSession(sessionId: String, scopes: Set<SafScope> = setOf(SafScope.Session, SafScope.Turn)): List<SafRoot> {
        val targets = roots.values.filter { it.sessionId == sessionId && it.scope in scopes }
        return targets.mapNotNull { revoke(it.uri) }
    }

    /**
     * 判定 [path] 是否落在某个已授予的根内（自身或子项，边界分隔，大小写不敏感，别名先归一）。
     *
     * 命中有效根 → [SafDecision.Allowed]；只命中一个已过期的临时根 → `saf_expired`；
     * 其余 → `saf_not_granted`。两条拒绝文案都告诉模型下一步该做什么。
     */
    /**
     * 只判定「是否允许」的快路径：与 [decide] 命中逻辑一致，但不构造 Denied 文案对象。
     * 供 file_search/file_list 对每条遍历结果调用（热路径），避免海量临时字符串与对象分配。
     */
    fun isAllowed(path: String, now: Long, sessionId: String? = null): Boolean {
        val n = ProtectedPaths.normalize(path, externalRoot).lowercase()
        return roots.values.any { root ->
            (root.scope == SafScope.Global || (sessionId != null && root.sessionId == sessionId)) &&
                !root.expired(now) && covers(root, n)
        }
    }

    fun decide(path: String, now: Long, sessionId: String? = null): SafDecision {
        val n = ProtectedPaths.normalize(path, externalRoot).lowercase()
        // 作用域隔离：只有 Global 根或属于本会话的根可见。会话间不共享私有授权。
        val visible = roots.values.filter { it.scope == SafScope.Global || (sessionId != null && it.sessionId == sessionId) }
        val matching = visible.filter { covers(it, n) }
        matching.firstOrNull { !it.expired(now) }?.let { return SafDecision.Allowed(it) }
        matching.firstOrNull()?.let { stale ->
            return SafDecision.Denied(
                SafDenial.EXPIRED,
                path,
                "Path '$path' was reachable through a temporary storage grant that expired at ${stale.expiresAt}. " +
                    "Ask the user to grant the folder again; nothing was read or changed.",
            )
        }
        if (platformUngrantable(path)) {
            return SafDecision.Denied(
                SafDenial.NOT_GRANTABLE,
                path,
                "Path '$path' is under the Downloads root. Android does not allow apps to grant the Downloads root; " +
                    "no authorization card can succeed for it. Ask the user to grant an existing subfolder inside Download, " +
                    "then create/read files inside that granted subfolder; nothing was read or changed.",
            )
        }
        return SafDecision.Denied(
            SafDenial.NOT_GRANTED,
            path,
            "Path '$path' is outside the storage roots the user granted to DSH. " +
                "Ask the user to grant this folder in DSH, or work inside a granted root; nothing was read or changed.",
        )
    }

    private fun covers(root: SafRoot, normalizedLowerPath: String): Boolean {
        val r = root.path.lowercase()
        return normalizedLowerPath == r || normalizedLowerPath.startsWith("$r/")
    }
}

/** 根的来源：用户自己选的（设置里添加）或按模型请求、经用户同意后授予的。 */
@Serializable
enum class SafSource { User, Request }

/** 一个 SAF 白名单根。[path] 是归一后的规范绝对路径前缀，[uri] 是系统 tree URI（撤销时回传给系统）。 */
@Serializable
data class SafRoot(
    val uri: String,
    val path: String,
    val source: SafSource,
    val reason: String,
    val grantedAt: Long,
    /** 作用域：Global 跨会话可见；Session/Turn 仅 [sessionId] 会话可见。旧数据默认 Global。 */
    val scope: SafScope = SafScope.Global,
    /** Session/Turn 根的归属会话；Global 为 null。 */
    val sessionId: String? = null,
    /** null = 长期根；否则为该时刻（epoch ms）起失效（本轮 Turn 根的时间兜底）。 */
    val expiresAt: Long? = null,
) {
    fun expired(now: Long): Boolean = expiresAt != null && now >= expiresAt
}

/** 授权作用域。只有 [Global] 跨会话可见；[Session]/[Turn] 严格按 sessionId 隔离。 */
@Serializable
enum class SafScope { Global, Session, Turn }

/** 结构化判定结果；拒绝带稳定错误码，供工具层原样转成 `ToolResult.error(code, message)`。 */
sealed interface SafDecision {
    data class Allowed(val root: SafRoot) : SafDecision
    data class Denied(val code: String, val path: String, val message: String) : SafDecision
}

/** 拒绝错误码（稳定字符串，模型据此决定是请求授权还是放弃）。 */
object SafDenial {
    const val NOT_GRANTED = "saf_not_granted"
    const val EXPIRED = "saf_expired"
    /** Android 平台不允许授予该存储根（如 Downloads 根）；不可通过 JIT 授权卡解决。 */
    const val NOT_GRANTABLE = "saf_not_grantable"
}

/** reconcile 的分类结果：要撤销的、要释放系统授权的、要补回的 URI。 */
data class ReconcilePlan(
    val toRevoke: Set<String>,
    val toRelease: Set<String>,
    val toRestore: Set<String>,
)
