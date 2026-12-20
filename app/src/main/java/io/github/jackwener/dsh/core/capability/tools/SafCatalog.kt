package io.github.jackwener.dsh.core.capability.tools

import java.util.concurrent.Callable
import java.util.concurrent.Executors

/**
 * SAF 目录快照缓存（[SafCatalog]）：只做**加速**，不拥有授权、也不替代实时 SAF。
 *
 * 分层生命周期 + 授权次数加权：
 *  - 只缓存 [SafScope.Global] 根；[SafScope.Session]/[SafScope.Turn] 短命根一律走实时遍历。
 *  - 快照寿命 TTL = 作用域基值 × 授权次数（1..9）；本类只缓存 Global 根，但策略函数按
 *    作用域分层保留，[SafRootRegistry.grantCount] 越高 TTL 越长、内存淘汰越靠后。
 *  - 根撤销 / 过期（[SafRootsStore.onRevoked]）立刻清掉落在该路径下的快照。
 *  - 内存上限 [maxTotalEntries]：超限时淘汰「授权次数低 → 扫描时间旧」的根。
 *  - 任何写/删/移动（[invalidate]）立即丢掉对应根快照，下一次查询重新扫描——不写穿，
 *    因此不会把半更新的目录当完整事实。
 *
 * 不落盘：进程重启后按需重扫。索引只给 file_search / file_list 提供候选与展示；
 * 内容读取与一切写操作始终走实时 SAF；返回结果前仍逐条过 [SafRootRegistry.isAllowed]。
 */
internal class SafCatalog(
    private val maxTotalEntries: Int = 300_000,
    private val now: () -> Long = System::currentTimeMillis,
) {
    class Snapshot(
        val rootUri: String,
        val rootPath: String,
        val scope: SafScope,
        /** 每个目录一次列表查询的原样结果（保留 provider 顺序，供与实时遍历逐条等价）。 */
        val children: Map<String, List<SafEntry>>,
        val scannedAt: Long,
        val grantCount: Int,
    ) {
        val size: Int get() = children.values.sumOf { it.size }
    }

    private val lock = Any()
    private val snapshots = HashMap<String, Snapshot>()

    /** 换入一份扫描完成的根快照；超限时按「授权次数低 → 扫描旧」淘汰其他根。 */
    fun put(root: SafRoot, children: Map<String, List<SafEntry>>, grantCount: Int = 1, scannedAt: Long = now()) {
        synchronized(lock) {
            snapshots[root.uri] = Snapshot(root.uri, root.path, root.scope, children, scannedAt, grantCount.coerceIn(1, 9))
            trimLocked(keep = root.uri)
        }
    }

    fun snapshot(rootUri: String): Snapshot? = synchronized(lock) { snapshots[rootUri] }

    /** 是否仍在有效期内（TTL = 作用域基值 × 授权次数）。 */
    fun fresh(snap: Snapshot, at: Long = now()): Boolean {
        val ttl = SafCatalogPolicy.ttlMs(snap.scope, snap.grantCount)
        return at - snap.scannedAt in 0 until ttl
    }

    /** 授权撤销 / 过期：清掉该根以及任何落在它路径内的快照。 */
    fun dropPath(rootPath: String) {
        val r = rootPath.trimEnd('/')
        synchronized(lock) {
            snapshots.entries.removeIf { (_, s) ->
                val p = s.rootPath.trimEnd('/')
                p.equals(r, ignoreCase = true) || p.startsWith("$r/", ignoreCase = true)
            }
        }
    }

    fun drop(rootUri: String) {
        synchronized(lock) { snapshots.remove(rootUri) }
    }

    /** 写入/删除/移动后只丢覆盖该路径的根快照（下次查询重新扫描，绝不保留半更新清单）。 */
    fun invalidate(path: String) {
        val p = path.trimEnd('/')
        synchronized(lock) {
            snapshots.entries.removeIf { (_, s) ->
                val r = s.rootPath.trimEnd('/')
                p == r || p.startsWith("$r/")
            }
        }
    }

    /** 只保留仍有效的 Global 根快照（[activeRootPaths] 为当前有效 Global 根的规范路径）。 */
    fun retain(activeRootPaths: Set<String>) {
        synchronized(lock) {
            val lowered = activeRootPaths.map { it.trimEnd('/').lowercase() }.toSet()
            snapshots.entries.removeIf { (_, s) -> s.rootPath.trimEnd('/').lowercase() !in lowered }
        }
    }

    fun totalEntries(): Int = synchronized(lock) { snapshots.values.sumOf { it.size } }

    private fun trimLocked(keep: String) {
        var total = snapshots.values.sumOf { it.size }
        while (total > maxTotalEntries && snapshots.size > 1) {
            val victim = snapshots.values
                .filter { it.rootUri != keep }
                .minWithOrNull(compareBy<Snapshot>({ it.grantCount }, { it.scannedAt }))
                ?: break
            snapshots.remove(victim.rootUri)
            total = snapshots.values.sumOf { it.size }
        }
    }
}

/** 快照寿命策略：按作用域分层 + 授权次数加权（线性，最多 9 倍）。纯逻辑，JVM 可单测。 */
internal object SafCatalogPolicy {
    private const val MINUTE = 60_000L

    fun ttlMs(scope: SafScope, grantCount: Int): Long {
        val base = when (scope) {
            SafScope.Turn -> MINUTE
            SafScope.Session -> 5 * MINUTE
            SafScope.Global -> 10 * MINUTE
        }
        return base * grantCount.coerceIn(1, 9)
    }
}

/**
 * 并行 SAF 扫描器：按广度优先逐层并发读取目录（默认并发 4），深度上限 16。
 * 任一目录失败或条目数超过 [maxEntries] 返回 null（绝不把半张清单当完整快照）。
 * 返回的 Map 保留每个目录的子项原始顺序。
 */
internal class SafScanner(private val saf: SafFs) {
    fun scan(root: SafRoot, maxEntries: Int = 200_000, workers: Int = 4): Map<String, List<SafEntry>>? {
        val out = LinkedHashMap<String, List<SafEntry>>()
        var total = 0
        var frontier = listOf(root.path.trimEnd('/'))
        var depth = 0
        val pool = Executors.newFixedThreadPool(workers.coerceAtLeast(1)) { r ->
            Thread(r, "saf-catalog-scan").apply { isDaemon = true }
        }
        try {
            while (frontier.isNotEmpty() && depth <= 16) {
                val tasks = frontier.map { dir -> Callable { saf.children(root, dir) } }
                val results = pool.invokeAll(tasks)
                val next = ArrayList<String>()
                for ((i, f) in results.withIndex()) {
                    val kids = try { f.get() } catch (_: Throwable) { return null }
                    val dir = frontier[i]
                    if (total + kids.size > maxEntries) return null
                    out[dir] = kids
                    total += kids.size
                    for (k in kids) if (k.dir) next += "$dir/${k.name}"
                }
                frontier = next
                depth++
            }
        } catch (_: Throwable) {
            return null
        } finally {
            pool.shutdownNow()
        }
        return out
    }
}

/**
 * 按快照做遍历，顺序与 [SafFs.forEachEntry] 保持一致：
 * sorted=true 时每目录「目录在前、名字小写升序」，sorted=false 时保留 provider 原序；
 * 深度优先，最多展开到第 16 层子目录（depth < 16 才继续下降）。
 */
internal object SafCatalogQuery {
    fun forEachEntry(
        snap: SafCatalog.Snapshot,
        startPath: String,
        recursive: Boolean,
        sorted: Boolean,
        allowed: (String) -> Boolean,
        sink: (String, SafEntry) -> Boolean,
    ) {
        val root = startPath.trimEnd('/')
        fun listing(dir: String): List<SafEntry> {
            val raw = snap.children[dir] ?: return emptyList()
            return if (sorted) raw.sortedWith(compareBy({ !it.dir }, { it.name.lowercase() })) else raw
        }
        fun visit(dir: String, depth: Int): Boolean {
            for (k in listing(dir)) {
                val childPath = "$dir/${k.name}"
                if (!allowed(childPath)) continue
                if (!sink(childPath, k)) return false
                if (recursive && k.dir && depth < 16 && !visit(childPath, depth + 1)) return false
            }
            return true
        }
        visit(root, 0)
    }
}
