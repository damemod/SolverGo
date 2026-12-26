package io.github.jackwener.dsh.core.platform.adb

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ssl.SSLSockets
import android.os.Build
import android.provider.Settings
import android.util.Log
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.platform.ShellResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.ssl.SSLSocket

/** Where DSH's own wireless-debugging ADB channel (#71) stands. */
sealed interface LocalAdbState {
    /** Android 10: no wireless debugging (pairing needs Android 11+). */
    data object Unsupported : LocalAdbState
    data object NotPaired : LocalAdbState
    /** Paired, switched off by the user (断开): never connects until turned on again. */
    data object Off : LocalAdbState
    data object Connecting : LocalAdbState
    /** Works: the last connection reached adbd as uid [uid]; [connected] while a connection is open (it closes when idle). */
    data class Ready(val connected: Boolean, val uid: Int?) : LocalAdbState
    /** Paired and on, but the last attempt failed. */
    data class Unreachable(val issue: Issue, val detail: String?) : LocalAdbState

    enum class Issue {
        /** No adbd service found / connection refused: wireless debugging is off (or Wi-Fi is). */
        WirelessDebuggingOff,
        /** adbd rejected the key: the pairing was removed on the phone. */
        PairingRemoved,
        Failed,
    }

    companion object {
        /** The state after a failed connect: what the user can do about [e]. */
        fun failed(e: Throwable?): LocalAdbState = when (e) {
            is AdbNotPairedException -> Unreachable(Issue.PairingRemoved, e.message)
            is NoPortException, is java.net.ConnectException -> Unreachable(Issue.WirelessDebuggingOff, e.message)
            else -> Unreachable(Issue.Failed, e?.message ?: e?.javaClass?.simpleName)
        }
    }

    val ready get() = this is Ready
    /** Set up and switched on (it may still fail to connect right now). */
    val pairedOn get() = this is Ready || this is Unreachable || this == Connecting
    /** Model-facing reason. */
    val reason: String get() = when (this) {
        Unsupported -> "DSH's own ADB channel needs Android 11+"
        NotPaired -> "DSH's own ADB channel (wireless debugging) is not paired"
        Off -> "DSH's own ADB channel is switched off"
        Connecting -> "DSH's own ADB channel is connecting"
        is Ready -> "DSH's own ADB channel is ready"
        is Unreachable -> when (issue) {
            Issue.WirelessDebuggingOff -> "wireless debugging is off (DSH's ADB channel cannot connect)"
            Issue.PairingRemoved -> "the phone no longer trusts DSH's ADB key (pair again)"
            Issue.Failed -> "DSH's ADB channel failed" + (detail?.let { ": $it" } ?: "")
        }
    }
}

/** No wireless-debugging service answered (mDNS found nothing, or the known ports are closed). */
class NoPortException(message: String) : IOException(message)

/**
 * P1-1: pure decisions for the wireless-debugging (adbd) lifecycle. Kept free of Android imports so
 * the "reduce the shared adbd attack surface" rules are unit-testable. ADB is a consumer of adbd, so
 * when DSH is not actively using the channel the system wireless-debugging port should be off; only
 * an explicit reconnect or a user-enabled auto-open may bring it back.
 */
object AdbWifiPolicy {
    /** Idle minutes accepted by the settings; anything outside is clamped. */
    const val IDLE_MINUTES_MIN = 1
    const val IDLE_MINUTES_MAX = 30
    const val IDLE_MINUTES_DEFAULT = 3
    val IDLE_MINUTE_CHOICES = listOf(1, 3, 10, 30)

    fun idleMillis(idleMinutes: Int): Long =
        idleMinutes.coerceIn(IDLE_MINUTES_MIN, IDLE_MINUTES_MAX) * 60_000L

    /**
     * P1-7 A: may the idle timer switch the shared adbd off? When [autoClose] is false the user chose
     * "never disconnect" (alwaysOn) — we keep both the connection and adbd up.
     */
    fun mayCloseOnIdle(autoClose: Boolean): Boolean = autoClose

    /**
     * May a background (non-button) action turn the system wireless debugging back on? An explicit
     * [userInitiated] reconnect always wins; otherwise only the silent-reconnect opt-in allows it.
     */
    fun mayAutoEnable(userInitiated: Boolean, silentReconnect: Boolean): Boolean = userInitiated || silentReconnect

    /**
     * After the ADB connection is lost: in alwaysOn mode ([autoClose]=false) always reconnect to hold
     * the connection; otherwise reconnect only while adbd is still on AND silent reconnect is enabled
     * (a manual-off user is not chased by mDNS churn).
     */
    fun mayReconnectAfterLoss(autoClose: Boolean, wifiStillOn: Boolean, silentReconnect: Boolean): Boolean =
        !autoClose || (wifiStillOn && silentReconnect)

    /**
     * P1-1 "会话结束即关": at a local session's turn end, close adbd only when no real adb
     * activity is in flight and none happened inside the grace window.
     *
     * SECURITY: [adbActive] MUST come from LocalAdb's own exec bookkeeping — never from a
     * session's declared `running` state. A prompt-injected session can keep `running` true
     * forever by sending more requests without ever calling an adb tool; that would pin adbd
     * open (a soft boundary). Only a *real* adb command extends the window, so a session that
     * merely talks cannot keep the shared root shell alive.
     *
     * [autoClose] excludes an alwaysOn ("never disconnect") user. Pure logic, no Android imports.
     */
    fun mayCloseOnSessionEnd(autoClose: Boolean, adbActive: Boolean): Boolean =
        autoClose && !adbActive

    /**
     * 空闲计时器到期时是否关闭"系统"无线调试端口。[closeWithoutConnection] 是用户子开关：
     *  - true：即使 DSH 此刻没有自己的连接也关；
     *  - false：只有 DSH 仍持有 [dshHoldsConnection] 自己的连接时才关，避免误伤后来为其他
     *    调试客户端开启的 adbd 端口（exec 在取得连接前被拒却仍重挂的 timer 场景）。
     *
     * 纯逻辑，无 Android 依赖，JVM 可测。默认值 true 由 LocalAdb 的 SharedPreferences 提供。
     */
    fun mayCloseWifiOnIdle(closeWithoutConnection: Boolean, dshHoldsConnection: Boolean): Boolean =
        closeWithoutConnection || dshHoldsConnection

    /** Grace after the last real adb exec during which a session end still counts as "active". */
    const val SESSION_END_GRACE_MS = 2_000L
    /** True while a real adb command is in flight or just finished inside the grace window. Pure timing, JVM-testable. */
    fun adbActive(inFlight: Int, lastExecElapsedMs: Long): Boolean =
        inFlight > 0 || lastExecElapsedMs in 0 until SESSION_END_GRACE_MS
}

/** The pairing flow the settings card and the notification drive; null = not pairing. */
data class AdbPairingFlow(
    /** The pairing service's port from mDNS (the dialog is open), or null while waiting for it. */
    val port: Int? = null,
    val busy: Boolean = false,
    val error: AdbPairingException.Kind? = null,
    val errorDetail: String? = null,
)

/**
 * A Shizuku-free shell user (uid 2000) through the phone's own adbd (#71): pair once with the
 * wireless-debugging code (SPAKE2 over TLS, [AdbPairing]), then connect to 127.0.0.1 on the TLS
 * port ([AdbConnection], port from mDNS or typed by the user) with DSH's key, which lives only in
 * app-private storage. Connections open on demand and close after a short idle time, so the
 * system's "wireless debugging connected" state does not linger. Shizuku stays first wherever it
 * is ready ([io.github.jackwener.dsh.core.platform.DeviceShell]).
 */
@Singleton
class LocalAdb @Inject constructor(@ApplicationContext private val context: Context) {
    private val prefs = context.getSharedPreferences("local_adb", Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val connectLock = Mutex()
    private val pairLock = Mutex()
    @Volatile private var conn: AdbConnection? = null
    @Volatile private var lastFailureAt = 0L
    // P1-1 "会话结束即关": real adb activity only (never a session's declared running state).
    private val inFlight = AtomicInteger(0)
    @Volatile private var lastExecAt = 0L
    private val idleJob = AtomicReference<Job?>(null)
    private var pairingMdns: AdbMdns? = null
    private var pairingTimeout: Job? = null

    private val _state = MutableStateFlow(initialState())
    val state: StateFlow<LocalAdbState> = _state.asStateFlow()
    private val _pairing = MutableStateFlow<AdbPairingFlow?>(null)
    val pairing: StateFlow<AdbPairingFlow?> = _pairing.asStateFlow()

    val supported: Boolean get() = Build.VERSION.SDK_INT >= 30
    private val paired get() = prefs.getBoolean(KEY_PAIRED, false)
    private val enabled get() = prefs.getBoolean(KEY_ENABLED, true)

    /**
     * P1-7 A: the three adbd lifecycle knobs — a device-level shared-root policy. They live in this
     * class's own SharedPreferences because LocalAdb is their only consumer; no DataStore hop needed.
     * P1-1's KEY_AUTO_ENABLE is reused as [silentReconnect] (same meaning, renamed for clarity).
     */
    /** "空闲自动关": false = alwaysOn, keep both connection and adbd up even when idle. */
    private val autoClose get() = prefs.getBoolean(KEY_AUTO_CLOSE, true)
    /** Life span of an idle session before auto-close, clamped to the offered choices. */
    private val idleMinutes get() = prefs.getInt(KEY_IDLE_MINUTES, AdbWifiPolicy.IDLE_MINUTES_DEFAULT)
    /** "AI 静默重连": may a background action turn adbd back on without a button tap. */
    private val silentReconnect get() = prefs.getBoolean(KEY_AUTO_ENABLE, true)
    /**
     * 子开关：空闲计时器到期且 DSH 此刻没有自己的连接时，是否仍关闭系统无线调试。
     * true = 总是关；false = 只关 DSH 自己持有的连接，避免误伤后来为其他调试客户端开启的
     * adbd 端口。UI 开关后续单独提交（本提交只做逻辑）。
     */
    private val closeWifiWithoutConnection get() = prefs.getBoolean(KEY_CLOSE_WIFI_WITHOUT_CONN, true)
    fun setCloseWifiWithoutConnection(enabled: Boolean) = prefs.edit().putBoolean(KEY_CLOSE_WIFI_WITHOUT_CONN, enabled).apply()
    val isCloseWifiWithoutConnection get() = closeWifiWithoutConnection

    fun setAutoClose(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_CLOSE, enabled).apply()
        // Switching to alwaysOn must also release an already-scheduled idle close.
        if (!enabled) {
            idleJob.getAndSet(null)?.cancel()
        } else if (conn?.isOpen == true) {
            // Re-enabling the timer must actually arm it, otherwise the connection can stay up
            // indefinitely until some unrelated activity calls touch().
            touch()
        }
    }
    fun setIdleMinutes(minutes: Int) = prefs.edit().putInt(
        KEY_IDLE_MINUTES, minutes.coerceIn(AdbWifiPolicy.IDLE_MINUTES_MIN, AdbWifiPolicy.IDLE_MINUTES_MAX)).apply()
    fun setSilentReconnect(enabled: Boolean) = prefs.edit().putBoolean(KEY_AUTO_ENABLE, enabled).apply()

    val isAutoClose get() = autoClose
    val idleMinutesSetting get() = idleMinutes
    val isSilentReconnect get() = silentReconnect

    /** P1-1: read the system wireless-debugging switch. Reading global settings needs no write permission. */
    private fun isWirelessDebuggingOn(): Boolean =
        runCatching { Settings.Global.getInt(context.contentResolver, ADB_WIFI_ENABLED, 0) == 1 }.getOrDefault(false)

    private fun setWirelessDebugging(on: Boolean): Boolean {
        if (!canWriteSecureSettings()) return false
        if (isWirelessDebuggingOn() == on) return false
        return runCatching {
            Settings.Global.putInt(context.contentResolver, ADB_WIFI_ENABLED, if (on) 1 else 0)
        }.getOrDefault(false)
    }

    init {
        // Back from Settings (wireless debugging turned on?): try again without a tap.
        scope.launch(Dispatchers.Main) {
            ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    // P1-7 A: a background resume is not a user tap — never flip KEY_ENABLED here.
                    // Auto-enabling adbd is governed inside connect()/turnOnWirelessDebugging() by
                    // AdbWifiPolicy.mayAutoEnable(userInitiated, silentReconnect), so a manual user
                    // is not silently chased and a silent-reconnect opt-in is honoured.
                    if (_state.value is LocalAdbState.Unreachable)
                        scope.launch { connect(userInitiated = false, autoEnable = AdbWifiPolicy.mayAutoEnable(false, silentReconnect)) }
                }
            })
        }
    }

    private fun initialState(): LocalAdbState = when {
        Build.VERSION.SDK_INT < 30 -> LocalAdbState.Unsupported
        !prefs.getBoolean(KEY_PAIRED, false) -> LocalAdbState.NotPaired
        !prefs.getBoolean(KEY_ENABLED, true) -> LocalAdbState.Off
        else -> LocalAdbState.Ready(connected = false, uid = prefs.getInt(KEY_UID, -1).takeIf { it >= 0 })
    }

    private val key: AdbKey by lazy {
        AdbKey.loadOrCreate(File(context.noBackupFilesDir, "adb/adbkey"), "DSH@" + (Build.MODEL ?: "android").replace(' ', '_'))
    }

    // ---- shell ------------------------------------------------------------------------------

    /**
     * True when a command can run now, connecting if needed. A failed attempt is not repeated for
     * [RETRY_AFTER_MS] (tools fall back instead of each waiting for a timeout); [force] skips that.
     */
    suspend fun ensureConnected(force: Boolean = false): Boolean {
        if (!supported || !paired || !enabled) return false
        if (conn?.isOpen == true) return true
        if (!force && _state.value is LocalAdbState.Unreachable && System.currentTimeMillis() - lastFailureAt < RETRY_AFTER_MS) return false
        return connect(userInitiated = force, autoEnable = true) != null
    }

    /**
     * Structured argv on the ADB channel. adbd invokes its own shell for `shell,v2,raw:`, so argv
     * is single-quote escaped (no argument can expand shell syntax); Shizuku runs execArgv directly.
     */
    suspend fun execArgv(argv: List<String>, timeoutMs: Long): ShellResult =
        exec(io.github.jackwener.dsh.core.capability.CommandCatalog.quoteArgv(argv), timeoutMs)

    /**
     * Main-display screenshot through the paired ADB channel (binary-safe `screencap -p`), scaled
     * and JPEG-encoded like the Shizuku user-service path. Null when the channel is not ready.
     */
    suspend fun captureMain(maxWidth: Int): ByteArray? {
        if (!ensureConnected(false)) return null
        inFlight.incrementAndGet()
        lastExecAt = android.os.SystemClock.elapsedRealtime()
        idleJob.getAndSet(null)?.cancel()
        try {
            val c = conn ?: return null
            val r = kotlinx.coroutines.runInterruptible(Dispatchers.IO) {
                c.execBytes("screencap -p", 12_000, 16 * 1024 * 1024)
            }
            if (r.code != 0 || r.data.isEmpty()) return null
            val bmp = BitmapFactory.decodeByteArray(r.data, 0, r.data.size) ?: return null
            val scaled = if (maxWidth in 1 until bmp.width)
                Bitmap.createScaledBitmap(bmp, maxWidth, bmp.height * maxWidth / bmp.width, true) else bmp
            val out = ByteArrayOutputStream()
            scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
            if (scaled !== bmp) scaled.recycle()
            bmp.recycle()
            return out.toByteArray()
        } catch (e: Throwable) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            return null
        } finally {
            if (inFlight.decrementAndGet() == 0) touch()
        }
    }

    /** Runs [command] as the shell user; throws [IOException] when the channel is not usable. */
    suspend fun exec(command: String, timeoutMs: Long): ShellResult {
        // Fork bookkeeping: real adb activity only (never a session's declared running state).
        // Counted for the whole attempt (including connect), so an idle tick cannot close the
        // connection underneath a command. lastExecAt feeds the session-end grace window.
        inFlight.incrementAndGet()
        lastExecAt = android.os.SystemClock.elapsedRealtime()
        try {
            repeat(2) {
                // Never force a retry: `force` doubles as "the user asked to connect", which flips
                // KEY_ENABLED on and may re-enable the shared adbd port. A background retry must not
                // do either; the silent-reconnect opt-in already governs adbd re-enable inside connect().
                // Only AdbClosedException is retried: AdbConnection throws it strictly before the
                // command is sent, so a retry cannot replay a non-idempotent command.
                if (!ensureConnected(force = false)) throw IOException(_state.value.reason)
                val c = conn ?: return@repeat
                idleJob.getAndSet(null)?.cancel()
                try {
                    return kotlinx.coroutines.runInterruptible(Dispatchers.IO) { c.exec(command, timeoutMs) }
                } catch (_: AdbClosedException) {
                    // Closed (idle timeout, adbd restart) before the command went out: retry once on
                    // a fresh connection. Any other IOException means the command may already have
                    // run on the device ("adb connection lost" after send, adbd refusing the shell
                    // service) — surface it, never replay.
                }
            }
            throw IOException(_state.value.reason)
        } finally {
            // Keep lastExecAt: the grace window after the last real exec is what closeOnSessionEnd checks.
            if (inFlight.decrementAndGet() == 0) {
                // The last in-flight command just ended. If the idle tick fired during this command
                // it skipped itself (inFlight>0) and no timer is pending; re-arm now so idle
                // auto-close still happens. touch() is idempotent (cancel + relaunch).
                touch()
            }
        }
    }

    /** Exposes real adb activity to SessionStore's turn-end cleanup (never derived from session.running). */
    fun isAdbActive(): Boolean =
        AdbWifiPolicy.adbActive(inFlight.get(), android.os.SystemClock.elapsedRealtime() - lastExecAt)

    /** P1-1 "会话结束即关" gate: autoClose user and no real adb command in flight/grace. */
    fun shouldCloseOnSessionEnd(): Boolean =
        AdbWifiPolicy.mayCloseOnSessionEnd(autoClose, isAdbActive())

    /**
     * P1-7 A: after [idleMinutes] of inactivity, close the connection and the shared adbd port —
     * but only in "空闲自动关" mode. alwaysOn (autoClose=false) keeps both up and schedules no timer.
     * The next command reconnects (about a second). setWirelessDebugging is a no-op without
     * WRITE_SECURE_SETTINGS, so a Shizuku-only user is never locked out.
     */
    private fun touch() {
        if (inFlight.get() > 0) return
        if (!AdbWifiPolicy.mayCloseOnIdle(autoClose)) {
            idleJob.getAndSet(null)?.cancel()
            return
        }
        val next = scope.launch {
            delay(AdbWifiPolicy.idleMillis(idleMinutes))
            // A running command (adb_shell may take 240s > the 60s minimum idle) must not have
            // its connection closed underneath it. Skip this tick; exec's finally touch() rearms.
            if (inFlight.get() > 0) return@launch
            connectLock.withLock {
                // Re-check under the lock: a command may have started during the delay.
                if (inFlight.get() > 0) return@withLock
                // 记录到期这一刻 DSH 是否真的持有自己的连接：exec 在取得连接前被拒却仍重挂的
                // timer 会在这里看到 conn==null。保守模式下据此不关系统 adbd，避免误伤后来
                // 为其他调试客户端开启的无线调试端口。
                val heldOwnConnection = conn != null
                conn?.let { it.onClosed = null; it.close() }
                conn = null
                _state.update { if (it is LocalAdbState.Ready) it.copy(connected = false) else it }
                // Re-check: the user may have flipped to alwaysOn while we were waiting.
                if (AdbWifiPolicy.mayCloseOnIdle(autoClose) &&
                    AdbWifiPolicy.mayCloseWifiOnIdle(closeWifiWithoutConnection, heldOwnConnection))
                    setWirelessDebugging(false)
            }
        }
        idleJob.getAndSet(next)?.cancel()
    }

    /**
     * P1-1 "会话结束即关": close the ADB connection and the shared adbd port after the last local
     * session's turn ends — WITHOUT flipping [KEY_ENABLED]. Unlike [disconnect] (an explicit user
     * action), this is a background lifecycle cleanup: the next command must still be able to
     * reconnect on demand through [ensureConnected], so [enabled] stays true and only the transport
     * and the system wireless-debugging port go down. A silent reconnect may bring it back; a
     * manual user keeps the reconnect button. No-op for a Shizuku-only user (setWirelessDebugging
     * is a no-op without WRITE_SECURE_SETTINGS).
     */
    suspend fun closeOnSessionEnd() = connectLock.withLock {
        idleJob.getAndSet(null)?.cancel() // an idle timer armed for this connection must not race us
        conn?.let { it.onClosed = null; it.close() }
        conn = null
        _state.update { if (it is LocalAdbState.Ready) it.copy(connected = false) else it }
        // Re-check under the lock flips are impossible, but honour a user turning alwaysOn on meanwhile.
        if (AdbWifiPolicy.mayCloseOnIdle(autoClose)) setWirelessDebugging(false)
    }

    // ---- connect / disconnect ---------------------------------------------------------------

    /** Connects (port: [manualPort], else the last one, else mDNS); null when it failed (see [state]). */
    suspend fun connect(manualPort: Int? = null, userInitiated: Boolean = false, autoEnable: Boolean = userInitiated): AdbConnection? = connectLock.withLock {
        conn?.takeIf { it.isOpen }?.let { return it }
        if (!supported || !paired) return null
        if (manualPort != null && manualPort !in 1..65535) {
            _state.value = LocalAdbState.Unreachable(LocalAdbState.Issue.Failed, "invalid port $manualPort")
            return null
        }
        if (userInitiated) prefs.edit().putBoolean(KEY_ENABLED, true).apply()
        if (!enabled) return null
        _state.value = LocalAdbState.Connecting
        val result = runCatching { withContext(Dispatchers.IO) { open(manualPort, autoEnable, userInitiated) } }
        val c = result.getOrNull()
        if (c == null) {
            val e = result.exceptionOrNull()
            Log.i(TAG, "connect failed: $e")
            lastFailureAt = System.currentTimeMillis()
            _state.value = LocalAdbState.failed(e)
            return null
        }
        conn = c
        c.onClosed = { err -> onLost(c, err) }
        if (!c.isOpen) {
            onLost(c, null)
            return null
        }
        val uid = withContext(Dispatchers.IO) {
            val u = runCatching { c.exec("id -u", 10_000).output.trim().toIntOrNull() }.getOrNull()
            selfGrantSecureSettings(c)
            u
        }
        if (uid != null) prefs.edit().putInt(KEY_UID, uid).apply()
        _state.value = LocalAdbState.Ready(connected = true, uid = uid)
        touch()
        return c
    }

    private fun onLost(c: AdbConnection, err: Throwable?) {
        // The identity check AND the clear of `conn` must be atomic against connect()/the idle
        // timer, which both mutate `conn` under connectLock. Previously a stale callback that read
        // `conn !== c` as false could be suspended before `conn = null`; a fresh connection could be
        // installed in between, then cleared by this old callback, leaving UI Ready with no transport.
        // AdbConnection.shutdown fires onClosed once, but onClosed is cleared without a lock in a few
        // paths (idle/closeOnSessionEnd/disconnect) — serialize here to be safe.
        var lostCurrent = false
        scope.launch {
            connectLock.withLock {
                if (conn !== c) return@withLock
                conn = null
                lostCurrent = true
                Log.i(TAG, "connection lost: $err")
                // The transport is gone: never leave the UI showing Ready(connected=true) with no
                // reconnect button. Drop to connected=false (keeps uid) before deciding; connect()
                // overwrites this with Connecting/Ready when a reconnect is actually attempted.
                _state.update { if (it is LocalAdbState.Ready) it.copy(connected = false) else it }
            }
            if (!lostCurrent) return@launch
            // P1-7 A: alwaysOn reconnects unconditionally to hold the session; otherwise only when
            // adbd is still on AND silent reconnect is enabled. A manual-off user is not chased by
            // mDNS churn. Decide outside the lock: connect() acquires connectLock itself.
            if (!AdbWifiPolicy.mayReconnectAfterLoss(autoClose, isWirelessDebuggingOn(), silentReconnect)) return@launch
            delay(1_000)
            // A background reconnect must never flip wireless debugging back on by itself.
            connect(autoEnable = false)
        }
    }

    /** 断开: closes the connection and stays off until the user connects again. */
    fun disconnect() {
        prefs.edit().putBoolean(KEY_ENABLED, false).apply()
        scope.launch {
            connectLock.withLock {
                conn?.let { it.onClosed = null; it.close() }
                conn = null
                idleJob.getAndSet(null)?.cancel()
                _state.value = if (paired) LocalAdbState.Off else LocalAdbState.NotPaired
                // P1-1: an explicit 断开 also drops the shared adbd wireless port. setWirelessDebugging
                // is a no-op unless we can reopen it later, so no Shizuku-only user is locked out.
                setWirelessDebugging(false)
            }
        }
    }

    private suspend fun open(manualPort: Int?, autoEnable: Boolean, userInitiated: Boolean = autoEnable): AdbConnection {
        val candidates = buildList {
            manualPort?.let { add(it) }
            prefs.getInt(KEY_PORT, 0).takeIf { it > 0 && it != manualPort }?.let { add(it) }
        }
        var last: Exception? = null
        for (port in candidates) {
            try { return openOn(port) } catch (e: AdbNotPairedException) { throw e } catch (e: IOException) { last = e }
        }
        if (manualPort != null) throw last ?: NoPortException("port $manualPort did not answer")
        // P1-1: wireless debugging is usually off after idle/reboot (we now close it when the
        // session ends). Reopen it when the user opted in to auto-enable, or on an explicit
        // userInitiated connect; otherwise surface Unreachable so the UI offers the reconnect button.
        val port = findConnectPort(MDNS_WAIT_MS)
            ?: (if (autoEnable && turnOnWirelessDebugging(userInitiated)) findConnectPort(MDNS_WAIT_AFTER_ENABLE_MS) else null)
            ?: throw NoPortException("no wireless-debugging service found (is it on, with Wi-Fi connected?)")
        return openOn(port)
    }

    private fun openOn(port: Int): AdbConnection =
        AdbConnection.open(LOCALHOST, port, key).also { prefs.edit().putInt(KEY_PORT, port).apply() }

    private suspend fun findConnectPort(waitMs: Long): Int? = withContext(Dispatchers.Main) {
        val found = MutableStateFlow<Int?>(null)
        val mdns = AdbMdns(context, AdbMdns.TLS_CONNECT) { p -> if (p != null) found.value = p }.start()
        try { withTimeoutOrNull(waitMs) { found.first { it != null } } } finally { mdns.stop() }
    }

    private fun canWriteSecureSettings() = context.checkSelfPermission(WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    /**
     * P1-1: auto-enable the shared adbd wireless port only when the user has not opted out. An
     * explicit [userInitiated] connect always wins (that is the reconnect button the UI shows when
     * adbd is off). Returns true when we switched it on (so the caller waits for mDNS to settle).
     */
    private fun turnOnWirelessDebugging(userInitiated: Boolean = false): Boolean {
        if (isWirelessDebuggingOn()) return false
        if (!AdbWifiPolicy.mayAutoEnable(userInitiated = userInitiated, silentReconnect = silentReconnect)) return false
        return setWirelessDebugging(true)
    }

    /** One-time `pm grant` of WRITE_SECURE_SETTINGS (a development permission the shell user may grant). */
    private fun selfGrantSecureSettings(c: AdbConnection) {
        if (canWriteSecureSettings()) return
        runCatching { c.exec("pm grant ${context.packageName} $WRITE_SECURE_SETTINGS", 10_000) }
    }

    // ---- pairing ----------------------------------------------------------------------------

    /** Starts listening for the pairing dialog's service (mDNS) and shows the code-entry notification. */
    fun startPairing() {
        if (!supported) return
        stopPairingDiscovery()
        _pairing.value = AdbPairingFlow()
        pairingMdns = AdbMdns(context, AdbMdns.TLS_PAIRING) { port ->
            _pairing.update { it?.copy(port = port ?: it.port) }
            if (port != null) AdbPairingNotifier.showCodeEntry(context, port)
        }.also { m -> scope.launch(Dispatchers.Main) { m.start() } }
        AdbPairingNotifier.showWaiting(context)
        pairingTimeout?.cancel()
        pairingTimeout = scope.launch { delay(PAIRING_WINDOW_MS); if (_pairing.value?.busy == false) cancelPairing() }
    }

    fun cancelPairing() {
        stopPairingDiscovery()
        pairingTimeout?.cancel()
        _pairing.value = null
        AdbPairingNotifier.cancel(context)
    }

    private fun stopPairingDiscovery() {
        val m = pairingMdns ?: return
        pairingMdns = null
        scope.launch(Dispatchers.Main) { m.stop() }
    }

    /** Starts [pair] on the application scope (for BroadcastReceiver replies bounded by ANR timeout). */
    fun pairInBackground(code: String, port: Int? = null): Job = scope.launch { pair(code, port) }

    /** Runs [block] on the application scope (used by [AdbPairingReceiver] to bound `goAsync()`). */
    internal fun launchAsync(block: suspend () -> Unit): Job = scope.launch { block() }

    /**
     * Pairs with [code] on [port] (else the port mDNS found), then connects. Returns true on success;
     * failures land in [pairing] (and the notification) so the user can retry.
     */
    suspend fun pair(code: String, port: Int? = null): Boolean {
        if (!pairLock.tryLock()) return false
        try {
            val digits = code.filter { it.isDigit() }
            val p = (port ?: _pairing.value?.port)?.takeIf { it in 1..65535 }
            if (_pairing.value == null) _pairing.value = AdbPairingFlow(port = p)
            if (p == null) {
                fail(AdbPairingException.Kind.NoService, "pairing port unknown")
                return false
            }
            _pairing.update { it?.copy(busy = true, error = null, errorDetail = null) }
            AdbPairingNotifier.showBusy(context)
            val err = runCatching {
                withContext(Dispatchers.IO) { AdbPairing(key, ::exportKeyingMaterial).pair(LOCALHOST, p, digits) }
            }.exceptionOrNull()
            if (err != null) {
                val e = err as? AdbPairingException ?: AdbPairingException(AdbPairingException.Kind.Other, err.message ?: err.javaClass.simpleName, err)
                Log.i(TAG, "pairing failed: ${e.kind} ${e.message}")
                fail(e.kind, e.message)
                return false
            }
            prefs.edit().putBoolean(KEY_PAIRED, true).putBoolean(KEY_ENABLED, true).remove(KEY_PORT).apply()
            stopPairingDiscovery()
            pairingTimeout?.cancel()
            _pairing.value = null
            val c = connect(userInitiated = true)
            AdbPairingNotifier.showDone(context, connected = c != null)
            return true
        } finally {
            pairLock.unlock()
        }
    }

    private fun fail(kind: AdbPairingException.Kind, detail: String?) {
        _pairing.update { (it ?: AdbPairingFlow()).copy(busy = false, error = kind, errorDetail = detail) }
        AdbPairingNotifier.showFailed(context, kind, _pairing.value?.port)
    }

    /** RFC 5705 exporter: public on Android 12+, Conscrypt's own method on Android 11. */
    private fun exportKeyingMaterial(socket: SSLSocket, label: String, length: Int): ByteArray =
        if (Build.VERSION.SDK_INT >= 31) SSLSockets.exportKeyingMaterial(socket, label, null, length)
            ?: throw AdbPairingException(AdbPairingException.Kind.Unsupported, "TLS key export returned nothing")
        else try {
            Class.forName("com.android.org.conscrypt.Conscrypt")
                .getMethod("exportKeyingMaterial", SSLSocket::class.java, String::class.java, ByteArray::class.java, Int::class.javaPrimitiveType)
                .invoke(null, socket, label, null, length) as ByteArray
        } catch (e: ReflectiveOperationException) {
            throw AdbPairingException(AdbPairingException.Kind.Unsupported, "this Android 11 build does not expose TLS key export: ${e.message}", e)
        }

    /** One line for 诊断信息. */
    fun describe(): String = "${_state.value.reason}" + (if (paired) "; last port ${prefs.getInt(KEY_PORT, 0).takeIf { it > 0 } ?: "-"}" else "") +
        "; secure settings ${if (canWriteSecureSettings()) "granted" else "not granted"}"

    companion object {
        private const val TAG = "LocalAdb"
        const val LOCALHOST = "127.0.0.1"
        private const val KEY_PAIRED = "paired"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_AUTO_ENABLE = "auto_enable_wifi" // P1-7: now means silentReconnect
        private const val KEY_AUTO_CLOSE = "auto_close_wifi"
        private const val KEY_CLOSE_WIFI_WITHOUT_CONN = "close_wifi_without_conn" // default true
        private const val KEY_IDLE_MINUTES = "idle_minutes"
        private const val KEY_PORT = "port"
        private const val KEY_UID = "uid"
        private const val WRITE_SECURE_SETTINGS = "android.permission.WRITE_SECURE_SETTINGS"
        private const val ADB_WIFI_ENABLED = "adb_wifi_enabled"
        private const val RETRY_AFTER_MS = 20_000L
        private const val MDNS_WAIT_MS = 4_000L
        private const val MDNS_WAIT_AFTER_ENABLE_MS = 8_000L
        private const val PAIRING_WINDOW_MS = 10 * 60_000L
    }
}
