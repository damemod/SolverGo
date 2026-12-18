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

    init {
        scope.launch {
            settings.settings.map { it.safRoots }.distinctUntilChanged().collect { saved ->
                val now = System.currentTimeMillis()
                val current = registry.active(now)
                if (current.map { it.uri to it.path } != saved.map { it.uri to it.path }) {
                    registry.replaceAll(saved, now)
                }
                _roots.value = registry.active(now)
            }
        }
    }

    /** 授权一个文件夹：系统持久授权 + 登记 + 落盘；云盘等没有真实路径的位置返回 null（不登记）。 */
    fun grant(uri: android.net.Uri, source: SafSource, reason: String, ttlMs: Long? = null): SafRoot? {
        val root = SafRoots.grant(context, registry, uri, source, reason, ttlMs = ttlMs) ?: return null
        persist()
        return root
    }

    fun revoke(uri: String) {
        SafRoots.revoke(context, registry, uri)
        persist()
    }

    /** 启动对账：系统持久授权是执行点，注册表跟着系统走。 */
    fun reconcile() {
        SafRoots.reconcile(context, registry)
        persist()
    }

    /** [path] 现在是否落在某个已授予根内（会话工作目录、设置页展示用）。 */
    fun granted(path: String): Boolean =
        registry.decide(path, System.currentTimeMillis()) is SafDecision.Allowed

    private fun persist() {
        val snapshot = registry.active(System.currentTimeMillis())
        _roots.value = snapshot
        scope.launch { settings.setSafRoots(snapshot) }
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
