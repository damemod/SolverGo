package io.github.jackwener.dsh.core.capability.tools

import android.content.Context
import android.os.Environment
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.platform.SafRoots
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/**
 * SAF 白名单根的唯一持有者：内存注册表 [registry] + 落盘（SettingsRepository.safRoots）+ 对外
 * 可观察的根列表 [roots]。FileTools 用它做判定与 I/O，设置页用它展示/授权/撤销。
 *
 * 状态同步：设置流是唯一真值来源（重启后从磁盘恢复）；[grant]/[revoke]/[reconcile] 改注册表后
 * 立刻落盘，落盘引起的回流与内存一致时不覆盖，避免刚授权的根被旧值冲掉。
 */
@Singleton
class SafRootsStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
) {
    val registry = SafRootRegistry(Environment.getExternalStorageDirectory().canonicalPath)

    private val _roots = MutableStateFlow<List<SafRoot>>(emptyList())
    val roots: StateFlow<List<SafRoot>> = _roots.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /** 离开注册表的每一个根（撤销 / 过期 / 对账）都通知这里，带上它的规范路径。 */
    private val revokedListeners = java.util.concurrent.CopyOnWriteArrayList<(String) -> Unit>()

    fun onRevoked(listener: (String) -> Unit): () -> Unit {
        revokedListeners += listener
        return { revokedListeners.remove(listener) }
    }

    private fun notifyRevoked(before: Map<String, SafRoot>, after: Map<String, SafRoot>) {
        before.forEach { (uri, root) ->
            if (uri !in after) {
                catalog.dropPath(root.path)
                revokedListeners.forEach { runCatching { it(root.path) } }
            }
        }
    }

    /**
     * SAF 目录快照缓存（[SafCatalog]）：file_list / file_search 命中即返回，未命中或过期时
     * 做一次并行扫描再缓存。只保存 Global 根；撤销/过期即清（[notifyRevoked]）。
     */
    internal val catalog: SafCatalog = SafCatalog()

    private val scans = java.util.concurrent.ConcurrentHashMap<String, kotlinx.coroutines.Job>()

    /** 有效快照（仅 Global 根）；不存在或已过期返回 null，调用方退回实时遍历。 */
    internal fun freshSnapshot(root: SafRoot): SafCatalog.Snapshot? {
        if (root.scope != SafScope.Global) return null
        val snap = catalog.snapshot(root.uri) ?: return null
        return if (catalog.fresh(snap)) snap else null
    }

    /** 后台并行扫描并换入快照（同根同时只跑一个；扫描期间仍走实时遍历，不阻塞工具）。 */
    internal fun requestScan(root: SafRoot) {
        if (root.scope != SafScope.Global) return
        catalog.snapshot(root.uri)?.let { if (catalog.fresh(it)) return }
        scans.computeIfAbsent(root.uri) { uri ->
            scope.launch {
                try {
                    val entries = kotlinx.coroutines.withContext(Dispatchers.IO) {
                        SafScanner(SafFs(context, registry)).scan(root)
                    } ?: return@launch
                    if (registry.active(System.currentTimeMillis()).any { it.uri == uri }) {
                        catalog.put(root, entries, registry.grantCount(uri))
                    }
                } finally {
                    scans.remove(uri)
                }
            }
        }
    }

    private fun rootsByUri(): Map<String, SafRoot> = registry.snapshot().associateBy { it.uri }

    init {
        scope.launch {
            settings.settings.map { it.safRoots }.distinctUntilChanged().collect { saved ->
                val now = System.currentTimeMillis()
                // Compare the whole SafRoot, not just (uri, path): source / reason / grantedAt /
                // expiresAt all matter (a refreshed TTL or a changed source must flow back).
                // Keyed by uri so list order differences do not trigger a spurious replace.
                val before = rootsByUri()
                val current = before.values.filter { it.scope == SafScope.Global }.associateBy { it.uri }
                if (current != saved.associateBy { it.uri }) {
                    registry.replaceGlobal(saved, now)
                    notifyRevoked(before, rootsByUri())
                }
                _roots.value = registry.active(now)
            }
        }
    }

    /** 授权一个文件夹：Global 走系统持久授权 + 落盘；Session/Turn 仅内存登记。云盘等无真实路径返回 null。 */
    fun grant(
        uri: android.net.Uri, source: SafSource, reason: String, ttlMs: Long? = null,
        scope: SafScope = SafScope.Global, sessionId: String? = null,
    ): SafRoot? {
        val root = SafRoots.grant(context, registry, uri, source, reason, ttlMs = ttlMs, scope = scope, sessionId = sessionId)
            ?: return null
        persist()
        return root
    }

    fun revoke(uri: String) {
        val before = rootsByUri()
        SafRoots.revoke(context, registry, uri)
        notifyRevoked(before, rootsByUri())
        persist()
    }

    /** 清理某会话的私有根（Session/Turn），不落全局盘。 */
    fun revokeSession(sessionId: String, scopes: Set<SafScope> = setOf(SafScope.Session, SafScope.Turn)) {
        val before = rootsByUri()
        registry.revokeSession(sessionId, scopes)
        notifyRevoked(before, rootsByUri())
        persist()
    }

    /** 启动对账：系统持久授权是执行点，注册表跟着系统走。 */
    fun reconcile() {
        val before = rootsByUri()
        SafRoots.reconcile(context, registry)
        notifyRevoked(before, rootsByUri())
        persist()
    }

    /** [path] 在会话 [sessionId] 内是否已授权（null = 只看全局根）。 */
    fun granted(path: String, sessionId: String? = null): Boolean =
        registry.decide(path, System.currentTimeMillis(), sessionId) is SafDecision.Allowed

    /**
     * 一次共享存储写入的目标是否全部已被用户授予的 SAF 根覆盖（按会话作用域判定）。
     * 用户通过系统目录选择器授权父目录是明确同意；覆盖内的子路径不再被当成未授权外向写入
     * 重复弹审批卡，只保留危险操作/预设层的原有约束（ReadOnly 仍拒绝、dangerous 仍需确认）。
     * 目标无法解析/为空/任何一个不在有效根内时返回 false（fail closed）。
     */
    fun coversWrite(tool: String, args: String?, sessionId: String, externalRoot: String): Boolean {
        val targets = SharedStorageEgress.targets(tool, args, externalRoot) ?: return false
        if (targets.isEmpty() || targets.any { it.isBlank() }) return false
        val now = System.currentTimeMillis()
        return targets.all { registry.isAllowed(it, now, sessionId) }
    }

    /**
     * 授权前兑现校验：用户在系统目录选择器里选中的目录是否真的覆盖 [target]，
     * 并返回登记后的根（不覆盖返回 null，绝不建立无效授权导致反复弹卡）。
     * [pathOf] 把选择器返回的 tree URI 映射为规范路径（虚拟/网盘无真实路径返回 null）。
     */
    fun grantForTarget(
        uri: android.net.Uri, target: String, pathOf: (android.net.Uri) -> String?,
        source: SafSource, reason: String, scope: SafScope, sessionId: String?,
    ): SafRoot? {
        val selected = pathOf(uri)?.takeIf { it.isNotBlank() } ?: return null
        if (!registry.selectionCovers(target, selected)) return null
        return grant(uri, source, reason, scope = scope, sessionId = sessionId)
            ?.takeIf { registry.selectionCovers(target, it.path) }
    }

    private fun persist() {
        val snapshot = registry.active(System.currentTimeMillis())
        _roots.value = snapshot
        // 只落 Global 根：Session/Turn 根属于会话，绝不写全局盘（否则会话间共享）。
        scope.launch { settings.setSafRoots(snapshot.filter { it.scope == SafScope.Global }) }
    }
}

/** Compose / 非注入点取 [SafRootsStore]（HomeScreen 选工作目录时授权用）。 */
@EntryPoint
@InstallIn(SingletonComponent::class)
interface SafRootsEntryPoint {
    fun safRootsStore(): SafRootsStore
}

fun safRootsStore(context: Context): SafRootsStore =
    dagger.hilt.android.EntryPointAccessors.fromApplication(context.applicationContext, SafRootsEntryPoint::class.java).safRootsStore()
