package io.github.jackwener.dsh.core.platform

import android.content.Context
import android.content.Intent
import android.net.Uri
import io.github.jackwener.dsh.core.capability.tools.SafRoot
import io.github.jackwener.dsh.core.capability.tools.SafRootRegistry
import io.github.jackwener.dsh.core.capability.tools.SafScope
import io.github.jackwener.dsh.core.capability.tools.SafSource

/**
 * Android side of the SAF whitelist.
 *
 * [SafRootRegistry] holds the decision logic (pure, JVM-tested); this object owns the framework
 * calls and keeps the registry in sync with the system's persisted URI grants, which are the
 * source of truth: a root the system no longer grants is revoked here, and a persisted tree the
 * registry does not know is added back. The path mapping reuses [Workspace.pickedDir], so a tree
 * URI the app cannot map to a real folder (cloud providers, Downloads) is refused instead of
 * being recorded with a guessed path.
 */
object SafRoots {
    private const val FLAGS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION

    /**
     * Grant [uri] (a tree the user picked) to the app and record it in [registry]. Returns null when
     * the URI has no real folder on this device or the system refused to persist the grant; in both
     * cases nothing is recorded, so a failed grant never widens what the tools may reach.
     */
    fun grant(
        context: Context,
        registry: SafRootRegistry,
        uri: Uri,
        source: SafSource,
        reason: String,
        now: Long = System.currentTimeMillis(),
        ttlMs: Long? = null,
        scope: SafScope = SafScope.Global,
        sessionId: String? = null,
    ): SafRoot? {
        val path = Workspace.pickedDir(context, uri)?.dir?.path ?: return null
        // 只有 Global 根请求系统持久授权。Session/Turn 根若也 takePersistable，进程重启后
        // 内存态丢失但系统授权还在，reconcile 会把它当"未知持久授权"补回成 Global 根，
        // 造成会话私有授权跨会话泄漏。不请求持久授权即可从根上阻断。
        if (scope == SafScope.Global) {
            val persisted = runCatching { context.contentResolver.takePersistableUriPermission(uri, FLAGS) }.isSuccess
            if (!persisted) return null
        }
        return registry.grant(uri.toString(), path, source, reason, now, ttlMs?.let { now + it }, scope, sessionId)
    }

    /** Revoke [uri]: drop it from [registry] and release the system grant. */
    fun revoke(context: Context, registry: SafRootRegistry, uri: String) {
        registry.revoke(uri)
        runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(uri), FLAGS) }
    }

    /**
     * Startup reconciliation. The system's persisted grants are the truth: a registry root whose
     * grant is gone (user cleared it, app data restored, provider uninstalled) is revoked; a
     * persisted tree the registry does not know is added back as a user root.
     */
    fun reconcile(context: Context, registry: SafRootRegistry, now: Long = System.currentTimeMillis()) {
        val persisted = context.contentResolver.persistedUriPermissions
            .filter { it.isReadPermission || it.isWritePermission }
            .map { it.uri.toString() }
            .toSet()
        // 用全量快照（含过期）分类，而不是 active()——active() 会先清掉过期根，
        // 导致过期短期根被误判为"未知持久授权"而复活成永久 User 根（TTL 被绕过）。
        val plan = registry.reconcilePlan(registry.snapshot(), persisted, now)
        plan.toRevoke.forEach { registry.revoke(it) }
        // 过期短期根：系统授权可能还在，主动释放，避免下次重启又被当成遗留授权补回。
        plan.toRelease.forEach { s ->
            registry.revoke(s)
            runCatching { context.contentResolver.releasePersistableUriPermission(Uri.parse(s), FLAGS) }
        }
        plan.toRestore.forEach { s ->
            val uri = Uri.parse(s)
            val path = Workspace.pickedDir(context, uri)?.dir?.path ?: return@forEach
            registry.grant(s, path, SafSource.User, "restored from system grant", now)
        }
    }
}
