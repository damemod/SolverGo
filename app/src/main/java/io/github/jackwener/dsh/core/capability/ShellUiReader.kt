package io.github.jackwener.dsh.core.capability

import android.os.SystemClock
import io.github.jackwener.dsh.core.platform.DeviceShell
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Structure read through the shell user's `uiautomator dump` (Shizuku or DSH's ADB): the fallback
 * when the accessibility service is off. `uiautomator` can only see the default display, so this
 * reader is never used for the agent's background display — callers must not pass a display id
 * (an old `--display 8` attempt silently dumped display 0 and read DSH's own panel instead).
 *
 * Fixed argv only (uiautomator, rm, cat); no `sh -c`, no user-controlled arguments. The dump file
 * lives in the shell user's /data/local/tmp and is removed before each dump so a failed run can
 * never reuse a stale hierarchy.
 */
@Singleton
class ShellUiReader @Inject constructor(private val deviceShell: DeviceShell) {
    data class Outcome(val dump: UiHierarchy.Result?, val error: String? = null)

    private val lock = Any()
    @Volatile private var cachedAt = 0L
    @Volatile private var cached: UiHierarchy.Result? = null

    /** Reads the main display's hierarchy; [fresh] skips the short read cache (used after actions). */
    suspend fun read(fresh: Boolean = false): Outcome {
        if (!fresh) {
            val snapshot = synchronized(lock) {
                cached?.takeIf { SystemClock.elapsedRealtime() - cachedAt < CACHE_MS }
            }
            if (snapshot != null) return Outcome(snapshot)
        }
        if (!deviceShell.available()) return fail("no shell channel (Shizuku / ADB) is available")
        val rm = runCatching { deviceShell.execArgv(listOf("/system/bin/rm", "-f", DUMP_PATH), 4_000) }.getOrElse {
            return fail("could not run the shell user: ${it.message ?: it.javaClass.simpleName}")
        }
        if (rm.code != 0) return fail("could not clear the previous UI dump (exit ${rm.code})")
        val dump = runCatching {
            deviceShell.execArgv(listOf("/system/bin/uiautomator", "dump", "--compressed", DUMP_PATH), 15_000)
        }.getOrElse { return fail("uiautomator dump failed: ${it.message ?: it.javaClass.simpleName}") }
        if (dump.code != 0) {
            return fail("uiautomator dump exit ${dump.code}: ${dump.output.trim().take(240)}")
        }
        val cat = runCatching { deviceShell.execArgv(listOf("/system/bin/cat", DUMP_PATH), 6_000) }.getOrElse {
            return fail("could not read the UI dump: ${it.message ?: it.javaClass.simpleName}")
        }
        if (cat.code != 0) return fail("reading the UI dump failed (exit ${cat.code})")
        if (cat.output.length >= OUTPUT_CAP) {
            return fail("the UI hierarchy exceeded the shell output limit; use accessibility (screen structure) on this screen")
        }
        val parsed = UiHierarchy.parse(cat.output)
            ?: return fail("the UI hierarchy was empty or incomplete (uiautomator may have been stopped)")
        synchronized(lock) {
            cached = parsed
            cachedAt = SystemClock.elapsedRealtime()
        }
        return Outcome(parsed)
    }

    /** Drops the short cache; the next [read] dumps again. */
    fun invalidate() {
        synchronized(lock) { cached = null; cachedAt = 0L }
    }

    private fun fail(reason: String): Outcome = Outcome(null, reason)

    private companion object {
        const val DUMP_PATH = "/data/local/tmp/dsh_ui.xml"
        const val CACHE_MS = 250L
        /** ShellUserService keeps at most 64 000 chars; leave room for its newline framing. */
        const val OUTPUT_CAP = 63_000
    }
}
