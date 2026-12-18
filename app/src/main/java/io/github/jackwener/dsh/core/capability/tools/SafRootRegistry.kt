package io.github.jackwener.dsh.core.capability.tools

import kotlinx.serialization.Serializable
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicLong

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
    private val listeners = CopyOnWriteArrayList<(SafRoot) -> Unit>()
    private val epochCounter = AtomicLong(0)

    /** 规范路径（别名归一、折叠 `.` 和 `..`）。所有判定与映射都先走这里。 */
    fun canonical(path: String): String = ProtectedPaths.normalize(path, externalRoot)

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
    ): SafRoot {
        require(uri.isNotBlank()) { "uri must not be blank" }
        val root = SafRoot(uri, ProtectedPaths.normalize(path, externalRoot), source, reason, grantedAt, expiresAt)
        roots[uri] = root
        return root
    }

    /** Replace every root (startup load from persisted settings). Expired entries are dropped. */
    fun replaceAll(newRoots: Collection<SafRoot>, now: Long) {
        val next = newRoots.filter { !it.expired(now) }.associateBy { it.uri }
        roots.clear()
        roots.putAll(next)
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

    /** 当前有效的根（按授予时间排序）；顺带清掉已过期的条目。 */
    fun active(now: Long): List<SafRoot> {
        val it = roots.entries.iterator()
        while (it.hasNext()) {
            if (it.next().value.expired(now)) it.remove()
        }
        return roots.values.sortedBy { it.grantedAt }
    }

    /**
     * 判定 [path] 是否落在某个已授予的根内（自身或子项，边界分隔，大小写不敏感，别名先归一）。
     *
     * 命中有效根 → [SafDecision.Allowed]；只命中一个已过期的临时根 → `saf_expired`；
     * 其余 → `saf_not_granted`。两条拒绝文案都告诉模型下一步该做什么。
     */
    fun decide(path: String, now: Long): SafDecision {
        val n = ProtectedPaths.normalize(path, externalRoot).lowercase()
        val matching = roots.values.filter { covers(it, n) }
        matching.firstOrNull { !it.expired(now) }?.let { return SafDecision.Allowed(it) }
        matching.firstOrNull()?.let { stale ->
            return SafDecision.Denied(
                SafDenial.EXPIRED,
                path,
                "Path '$path' was reachable through a temporary storage grant that expired at ${stale.expiresAt}. " +
                    "Ask the user to grant the folder again; nothing was read or changed.",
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
    /** null = 长期根；否则为该时刻（epoch ms）起失效。 */
    val expiresAt: Long? = null,
) {
    fun expired(now: Long): Boolean = expiresAt != null && now >= expiresAt
}

/** 结构化判定结果；拒绝带稳定错误码，供工具层原样转成 `ToolResult.error(code, message)`。 */
sealed interface SafDecision {
    data class Allowed(val root: SafRoot) : SafDecision
    data class Denied(val code: String, val path: String, val message: String) : SafDecision
}

/** 拒绝错误码（稳定字符串，模型据此决定是请求授权还是放弃）。 */
object SafDenial {
    const val NOT_GRANTED = "saf_not_granted"
    const val EXPIRED = "saf_expired"
}
