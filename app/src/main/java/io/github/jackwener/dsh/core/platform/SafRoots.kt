package io.github.jackwener.dsh.core.platform

import android.content.Context
import android.content.Intent
import android.net.Uri
import io.github.jackwener.dsh.core.capability.tools.SafRoot
import io.github.jackwener.dsh.core.capability.tools.SafRootRegistry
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
    ): SafRoot? {
        val path = Workspace.pickedDir(context, uri)?.dir?.path ?: return null
        val persisted = runCatching { context.contentResolver.takePersistableUriPermission(uri, FLAGS) }.isSuccess
        if (!persisted) return null
        return registry.grant(uri.toString(), path, source, reason, now, ttlMs?.let { now + it })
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
        registry.active(now).filter { it.uri !in persisted }.forEach { registry.revoke(it.uri) }
        val known = registry.active(now).map { it.uri }.toSet()
        persisted.filter { it !in known }.forEach { s ->
            val uri = Uri.parse(s)
            val path = Workspace.pickedDir(context, uri)?.dir?.path ?: return@forEach
            registry.grant(s, path, SafSource.User, "restored from system grant", now)
        }
    }
}
