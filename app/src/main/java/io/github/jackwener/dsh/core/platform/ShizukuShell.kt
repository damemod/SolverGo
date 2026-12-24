package io.github.jackwener.dsh.core.platform

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.os.IBinder
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.core.capability.PermissionMissingException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import rikka.shizuku.Shizuku
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton

/** A finished shell command; [via] names the channel that ran it ("Shizuku" or "ADB"). */
data class ShellResult(val code: Int, val output: String, val via: String = "Shizuku")

/**
 * Thrown when a step needs the shell user and Shizuku is not [ShellState.Ready]. The capability
 * layer turns it into the Shizuku card in the composer slot and retries the call once it is ready.
 */
class ShellUnavailableException(val state: ShellState) : PermissionMissingException(SHIZUKU_WHAT)

/** PendingPermission.what for Shizuku; the composer slot renders the Shizuku card for it. */
const val SHIZUKU_WHAT = "Shizuku"

/**
 * Shell-user privileges through Shizuku (optional enhancement); availability comes from [ShellAccess].
 *
 * The user service is bound on demand and released after [ShizukuIdlePolicy] says the channel has
 * been idle long enough: a live binding holds a privileged binder thread and a uid-2000 process, so
 * it should not outlive actual use. Reclaiming is idle-based, never per-turn, because a rebind can
 * take >10 s on slow phones (#8).
 */
@Singleton
class ShizukuShell @Inject constructor(@ApplicationContext private val context: Context, val access: ShellAccess) {
    private val mutex = Mutex()
    @Volatile private var service: IShellService? = null
    /** The connection object of the live binding; `unbindUserService` needs the exact same instance. */
    @Volatile private var connection: ServiceConnection? = null
    /** Real command activity only (never a session's declared state), mirroring LocalAdb's bookkeeping. */
    private val inFlight = AtomicInteger(0)
    private val idleJob = AtomicReference<Job?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    init {
        // The binder dying (Shizuku stopped/restarted) drops our handle: forget both halves so the
        // next call binds from scratch, and drop the timer armed for the dead binding.
        Shizuku.addBinderDeadListener {
            service = null
            connection = null
            idleJob.getAndSet(null)?.cancel()
        }
    }

    /** Live check (refreshes [ShellAccess]); true when shell commands can run now. */
    val available: Boolean get() = access.refresh().ready

    private val args = Shizuku.UserServiceArgs(ComponentName(BuildConfig.APPLICATION_ID, ShellUserService::class.java.name))
        .daemon(false).processNameSuffix("shell").debuggable(BuildConfig.DEBUG).version(BuildConfig.VERSION_CODE)

    suspend fun service(): IShellService = mutex.withLock {
        service?.takeIf { it.asBinder().pingBinder() }?.let { return it }
        access.refresh().let { if (!it.ready) throw ShellUnavailableException(it) }
        val deferred = CompletableDeferred<IShellService>()
        val conn = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (binder != null && binder.pingBinder()) deferred.complete(IShellService.Stub.asInterface(binder))
            }
            override fun onServiceDisconnected(name: ComponentName?) {
                service = null
                connection = null
            }
        }
        withContext(Dispatchers.Main) { Shizuku.bindUserService(args, conn) }
        // Starting the shell user service can take >10 s on slow phones (#8). If it never connects (a
        // stale binding after Shizuku restarted), unbind it so the next call binds from scratch.
        val bound = withTimeoutOrNull(30_000) { deferred.await() }
        if (bound == null) {
            withContext(Dispatchers.Main) { runCatching { Shizuku.unbindUserService(args, conn, true) } }
            error("the Shizuku shell service did not start within 30 s; try again")
        }
        service = bound
        connection = conn
        bound
    }

    suspend fun exec(cmd: String, timeoutMs: Long = 30_000): ShellResult = withContext(Dispatchers.IO) {
        inFlight.incrementAndGet()
        idleJob.getAndSet(null)?.cancel()
        try {
            val raw = service().exec(cmd, timeoutMs)
            ShellResult(raw.substringBefore('\n').toIntOrNull() ?: -1, raw.substringAfter('\n'))
        } finally {
            if (inFlight.decrementAndGet() == 0) armIdle()
        }
    }

    /** Structured argv on the uid-2000 user service: direct execve, no `sh -c`. */
    suspend fun execArgv(argv: List<String>, timeoutMs: Long = 30_000): ShellResult = withContext(Dispatchers.IO) {
        inFlight.incrementAndGet()
        idleJob.getAndSet(null)?.cancel()
        try {
            val raw = service().execArgv(argv.toTypedArray(), timeoutMs)
            ShellResult(raw.substringBefore('\n').toIntOrNull() ?: -1, raw.substringAfter('\n'))
        } finally {
            if (inFlight.decrementAndGet() == 0) armIdle()
        }
    }

    /** Default-display screenshot through the uid-2000 user service (no accessibility needed). */
    suspend fun captureMain(maxWidth: Int): ByteArray? = withContext(Dispatchers.IO) {
        inFlight.incrementAndGet()
        idleJob.getAndSet(null)?.cancel()
        try {
            runCatching { service().captureMainDisplay(maxWidth) }.getOrNull()
        } finally {
            if (inFlight.decrementAndGet() == 0) armIdle()
        }
    }

    /**
     * (Re)arm the idle reclaim for the binding held right now. Idempotent: the previous timer is
     * cancelled, so a burst of commands extends the window instead of stacking timers.
     */
    private fun armIdle() {
        if (ShizukuIdlePolicy.busy(inFlight.get())) return
        val held = connection ?: return
        val next = scope.launch {
            delay(ShizukuIdlePolicy.idleMillis(ShizukuIdlePolicy.DEFAULT_MINUTES))
            // A command may have started during the delay: skip this tick, exec's finally re-arms.
            if (ShizukuIdlePolicy.busy(inFlight.get())) return@launch
            release(held)
        }
        idleJob.getAndSet(next)?.cancel()
    }

    /**
     * Unbind the user service [held] if it is still the live one. Takes the exact connection the
     * timer was armed for, so a binding installed by a later call is never torn down by an older
     * tick. `unbindUserService(args, conn, true)`: the third argument asks Shizuku to stop the
     * user service process once it is unbound, which is the point of reclaiming it.
     */
    private suspend fun release(held: ServiceConnection) = mutex.withLock {
        // Re-check under the lock: a command may have bound a new connection meanwhile.
        if (ShizukuIdlePolicy.busy(inFlight.get())) return@withLock
        if (!ShizukuIdlePolicy.mayReclaim(holdingBinding = connection === held)) return@withLock
        connection = null
        service = null
        withContext(Dispatchers.Main) { runCatching { Shizuku.unbindUserService(args, held, true) } }
    }

    /** Release the binding now (settings: "release Shizuku now"); no-op when nothing is held. */
    suspend fun releaseNow() {
        idleJob.getAndSet(null)?.cancel()
        val held = connection ?: return
        release(held)
    }

}
