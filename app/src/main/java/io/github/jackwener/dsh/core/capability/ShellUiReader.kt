package io.github.jackwener.dsh.core.capability

import android.os.SystemClock
import android.util.Log
import android.view.Display
import io.github.jackwener.dsh.core.platform.DeviceShell
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Structure read through the shell user's `uiautomator dump` (Shizuku or DSH's ADB): the fallback
 * when the accessibility service is off or the selected channel is shell.
 *
 * The main display keeps the smaller classic `uiautomator dump --compressed` path: it only dumps
 * the main screen's active window, so it never brings another display's data into the shell dump.
 * A background display is read with `uiautomator dump --windows` (line-structured XML, deliberately
 * without `--compressed` so the on-device line-address sed can isolate one `<display id="N">`),
 * and we never fall back to display 0 or to the classic main dump on failure.
 *
 * `--windows` writes every display into the shell-owned dump file, so the app never `cat`s that
 * file: a fixed `sed` range filter selects only the requested `<display id>` on the device and only
 * that slice is transferred back. A missing filter tool fails closed rather than transferring
 * another display's content. Fixed argv only (uiautomator, sed, rm, cat); no `sh -c`, no
 * user-controlled arguments. The dump file lives in the shell user's /data/local/tmp, is removed
 * before each dump and again in `finally` (including cancellation), and the whole
 * dump/read/remove sequence is serialized so two sessions cannot swap or read each other's
 * hierarchy. Output is parsed and returned as a normal [UiHierarchy.Result]; privacy
 * redaction/blocking still happens in ScreenPrivacy/ScreenTools, not here.
 */
@Singleton
class ShellUiReader @Inject constructor(private val deviceShell: DeviceShell) {
    data class Outcome(val dump: UiHierarchy.Result?, val error: String? = null)

    private data class Cached(val at: Long, val dump: UiHierarchy.Result)

    private val lock = Any()
    private val cache = HashMap<Int, Cached>()
    private val readLock = Mutex()

    /**
     * Reads [displayId]'s hierarchy; [fresh] skips the short per-display cache (used after
     * actions and right after hiding DSH's own panel). A failure for a background display is
     * returned as an error and never substituted with another display's hierarchy.
     */
    suspend fun read(displayId: Int = Display.DEFAULT_DISPLAY, fresh: Boolean = false): Outcome {
        if (displayId < 0) return fail("invalid screen id $displayId")
        if (!fresh) {
            val snapshot = synchronized(lock) {
                cache[displayId]?.takeIf { SystemClock.elapsedRealtime() - it.at < CACHE_MS }?.dump
            }
            if (snapshot != null) return Outcome(snapshot)
        }
        return readLock.withLock {
            if (!fresh) {
                val snapshot = synchronized(lock) {
                    cache[displayId]?.takeIf { SystemClock.elapsedRealtime() - it.at < CACHE_MS }?.dump
                }
                if (snapshot != null) return Outcome(snapshot)
            }
            if (!deviceShell.available()) return fail("no shell channel (Shizuku / ADB) is available")
            // Keep the main screen on its old single-display dump: it has a smaller attack surface
            // than the all-display `--windows` path and does not depend on sed. The background
            // screen is the only place that needs the multi-display dump + on-device display filter.
            val outcome = if (displayId == Display.DEFAULT_DISPLAY) readClassic() else readDisplays(displayId)
            if (outcome.dump != null) putCache(displayId, outcome.dump)
            return outcome
        }
    }

    private suspend fun readDisplays(displayId: Int): Outcome {
        clearDump()?.let { return fail(it) }
        try {
            val dump = try {
                deviceShell.execArgv(
                    windowDumpArgv(),
                    DUMP_TIMEOUT_MS,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return fail("uiautomator dump --windows failed: ${e.message ?: e.javaClass.simpleName}")
            }
            if (dump.code != 0) {
                return fail("uiautomator dump --windows exit ${dump.code}: ${dump.output.trim().take(240)}")
            }
            val filtered = try {
                deviceShell.execArgv(
                    listOf("/system/bin/sed", "-n", displayFilterScript(displayId), DUMP_PATH),
                    6_000,
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return fail("could not filter the UI dump to display $displayId: ${e.message ?: e.javaClass.simpleName}")
            }
            if (filtered.code != 0) {
                return fail("filtering the multi-display UI dump failed (sed exit ${filtered.code})")
            }
            if (filtered.output.length >= OUTPUT_CAP) {
                return fail("display $displayId's UI hierarchy exceeded the shell output limit; use accessibility or the OCR fallback")
            }
            if (filtered.output.isBlank()) {
                return fail("display $displayId was not present in the multi-display UI dump")
            }
            // Refuse any slice that still carries `<displays>` or another display's id instead of
            // letting foreign screen content enter the app's structure pipeline. Line-address sed
            // needs line-structured XML, which is why windowDumpArgv omits `--compressed`.
            val returnedDisplays = Regex("""<display\b[^>]*\bid="(\d+)"""").findAll(filtered.output)
                .mapNotNull { it.groupValues[1].toIntOrNull() }.toSet()
            if (filtered.output.contains("<displays") || returnedDisplays.any { it != displayId }) {
                return fail("the device-side display filter returned multiple displays; refusing to use the dump")
            }
            val parsed = UiHierarchy.parseDisplays(filtered.output, displayId)
                ?: return fail("display $displayId's UI hierarchy was incomplete")
            return Outcome(parsed)
        } finally {
            removeDumpQuietly()
        }
    }

    private suspend fun readClassic(): Outcome {
        clearDump()?.let { return fail(it) }
        try {
            val dump = try {
                deviceShell.execArgv(listOf("/system/bin/uiautomator", "dump", "--compressed", DUMP_PATH), 15_000)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return fail("uiautomator dump failed: ${e.message ?: e.javaClass.simpleName}")
            }
            if (dump.code != 0) {
                return fail("uiautomator dump exit ${dump.code}: ${dump.output.trim().take(240)}")
            }
            val cat = try {
                deviceShell.execArgv(listOf("/system/bin/cat", DUMP_PATH), 6_000)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return fail("could not read the UI dump: ${e.message ?: e.javaClass.simpleName}")
            }
            if (cat.code != 0) return fail("reading the UI dump failed (exit ${cat.code})")
            if (cat.output.length >= OUTPUT_CAP) {
                return fail("the UI hierarchy exceeded the shell output limit; use accessibility (screen structure) on this screen")
            }
            val parsed = UiHierarchy.parse(cat.output)
                ?: return fail("the UI hierarchy was empty or incomplete (uiautomator may have been stopped)")
            return Outcome(parsed)
        } finally {
            removeDumpQuietly()
        }
    }

    private suspend fun clearDump(): String? {
        val rm = runCatching { deviceShell.execArgv(listOf("/system/bin/rm", "-f", DUMP_PATH), 4_000) }.getOrElse {
            return "could not run the shell user: ${it.message ?: it.javaClass.simpleName}"
        }
        return if (rm.code != 0) "could not clear the previous UI dump (exit ${rm.code})" else null
    }

    private suspend fun removeDumpQuietly() {
        withContext(NonCancellable) {
            runCatching { deviceShell.execArgv(listOf("/system/bin/rm", "-f", DUMP_PATH), 4_000) }
                .onFailure { Log.w(TAG, "UI dump cleanup failed: ${it.message ?: it.javaClass.simpleName}") }
        }
    }

    private fun putCache(displayId: Int, dump: UiHierarchy.Result) {
        synchronized(lock) {
            cache[displayId] = Cached(SystemClock.elapsedRealtime(), dump)
        }
    }

    /** Drops the short cache; the next [read] dumps again. */
    fun invalidate() {
        synchronized(lock) { cache.clear() }
    }

    /** Drops only [displayId]'s cache entry (used after hiding DSH's own panel on that screen). */
    fun invalidate(displayId: Int) {
        synchronized(lock) { cache.remove(displayId) }
    }

    private fun fail(reason: String): Outcome = Outcome(null, reason)

    internal companion object {
        const val TAG = "ShellUiReader"
        const val DUMP_PATH = "/data/local/tmp/dsh_ui.xml"
        const val CACHE_MS = 250L
        /** ShellUserService keeps at most 64 000 chars; leave room for its newline framing. */
        const val OUTPUT_CAP = 63_000
        /** Multi-display dumps are larger/slower than a single-display dump. */
        const val DUMP_TIMEOUT_MS = 20_000L

        /**
         * `uiautomator dump --windows` writes `<display id="N">` and `</display>` on their own
         * lines only when `--compressed` is absent; `--compressed` minifies the whole dump into one
         * line, which makes any line-address sed range emit all displays at once.
         */
        fun windowDumpArgv(): List<String> =
            listOf("/system/bin/uiautomator", "dump", "--windows", DUMP_PATH)

        /**
         * sed address range selecting one `<display id="N">...</display>` block. The id is an
         * Int checked by [read], never user text; no `sh -c` is involved.
         */
        fun displayFilterScript(displayId: Int): String =
            "/<display id=\"$displayId\"/,/<\\/display>/p"
    }
}
