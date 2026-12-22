package io.github.jackwener.dsh.core.session

import kotlinx.coroutines.CancellationException

/**
 * Bounded retry policy for `android/session/permission` (P0′-SEC T0-5 fail-closed gate).
 *
 * The extension is registered by `@dsh-android/plugin-guard` through `sdk-extensions/resolve`.
 * A fresh engine generation or route change can answer the first request before the loader has
 * settled, so one transient failure must not abort an otherwise healthy turn. Deterministic
 * validation errors and a dead SDK channel are not retried: the former can never succeed, and
 * the latter can never succeed on the same peer.
 */
internal object PermissionPresetSync {
    const val ATTEMPTS = 3
    const val RETRY_BASE_MS = 150L

    fun shouldRetry(error: Throwable): Boolean {
        if (error is CancellationException) return false
        val message = error.message.orEmpty()
        return when {
            "unknown preset" in message || "requires a sessionId" in message -> false
            "channel closed" in message -> false
            else -> true
        }
    }
}
