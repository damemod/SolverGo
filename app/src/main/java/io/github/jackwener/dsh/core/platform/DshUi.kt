package io.github.jackwener.dsh.core.platform

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * The DSH activity that is currently resumed (the user's own approval / quick panel, or the main
 * screen). Screen tools use this to get DSH out of the way before they read or act on the user's
 * screen: an approval panel that stays on top steals both focus and the tap it just approved.
 *
 * Only activities are tracked. The floating ball / capsule are non-focusable system overlays and
 * never become the foreground app, so they are deliberately left alone.
 */
object DshUi {
    private val resumed = AtomicReference<WeakReference<Activity>?>(null)
    private val typingOwners = ConcurrentHashMap.newKeySet<String>()
    private val draftOwners = ConcurrentHashMap.newKeySet<String>()
    private val lastTypingAt = AtomicLong(0L)
    private val inputChanges = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    private fun signalInput() { inputChanges.tryEmit(Unit) }

    /** Called once from the main process; records resumed activities without holding them strongly. */
    fun install(app: Application) {
        app.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityStarted(activity: Activity) {}
            override fun onActivityResumed(activity: Activity) {
                resumed.set(WeakReference(activity))
            }
            override fun onActivityPaused(activity: Activity) {
                val current = resumed.get()?.get()
                if (current == null || current === activity) resumed.set(null)
            }
            override fun onActivityStopped(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {
                val current = resumed.get()?.get()
                if (current == null || current === activity) resumed.set(null)
            }
        })
    }

    /** True while some DSH activity has focus (and can therefore own the next tap). */
    fun isForeground(): Boolean = resumed.get()?.get()?.let { !it.isFinishing && !it.isDestroyed } == true

    /**
     * True while the user's composer has focus. Screen tools must not background DSH in that state:
     * `moveTaskToBack` pauses the Activity and dismisses the IME, destroying an in-progress draft
     * session. Instead the existing `self_window` refusal tells the model to wait or use the
     * agent display, so DSH's own screen never silently occludes the target app.
     */
    /** True while any composer is focused or still holds an unsent draft. */
    val isUserTyping: Boolean get() = typingOwners.isNotEmpty() || draftOwners.isNotEmpty()

    /** Focus or an edit: marks the composer as owning input and starts the typing-silence window. */
    fun noteTyping(owner: String = "default") {
        lastTypingAt.set(System.currentTimeMillis())
        typingOwners.add(owner)
        signalInput()
    }

    fun setUserTyping(on: Boolean, owner: String = "default") {
        if (on) {
            lastTypingAt.set(System.currentTimeMillis())
            typingOwners.add(owner)
        } else typingOwners.remove(owner)
        signalInput()
    }

    /** An unsent draft counts as input state even after the field loses focus. */
    fun setDraft(owner: String, has: Boolean) {
        if (has) draftOwners.add(owner) else draftOwners.remove(owner)
        signalInput()
    }

    fun clearInput(owner: String = "default") {
        typingOwners.remove(owner)
        draftOwners.remove(owner)
        signalInput()
    }

    /** True only while the composer is focused and the user actually edited it recently. */
    fun isInputActive(now: Long = System.currentTimeMillis()): Boolean =
        typingOwners.isNotEmpty() && InputBoundary.remainingMs(now, now, lastTypingAt.get(), true, false) > 0

    /**
     * Waits until the user finishes typing (focus loss / send), stops typing for [InputBoundary.IDLE_MS],
     * or the hard [InputBoundary.MAX_DEFER_MS] expires. A pending approval card never steals an
     * in-progress draft, yet can never be postponed indefinitely.
     */
    suspend fun awaitInputBoundary(enteredAt: Long = System.currentTimeMillis(), active: () -> Boolean = { true }) {
        while (active() && (typingOwners.isNotEmpty() || draftOwners.isNotEmpty())) {
            val now = System.currentTimeMillis()
            val wait = InputBoundary.remainingMs(now, enteredAt, lastTypingAt.get(),
                typingOwners.isNotEmpty(), draftOwners.isNotEmpty())
            if (wait <= 0) break
            // Wake on the actual focus/draft change or the exact boundary, never on a fixed poll.
            withTimeoutOrNull(wait) { inputChanges.first() }
        }
    }

    /**
     * Bounded wait for screen-control tools: pure reads keep running while the user composes.
     * Never adds a possibly unbounded deadline (CallContext defaults to Long.MAX_VALUE) to the
     * clock, and caps an unsent draft at [InputBoundary.MAX_DEFER_MS] so one forgotten draft
     * cannot stall a screen action for the whole tool budget.
     */
    suspend fun awaitInputIdle(
        timeoutMs: Long,
        clock: () -> Long = { SystemClock.elapsedRealtime() },
        tick: suspend (Long) -> Unit = { delay(it) },
    ): Boolean {
        val started = clock()
        val cap = timeoutMs.coerceIn(0L, InputBoundary.MAX_DEFER_MS)
        while (isUserTyping) {
            val left = cap - (clock() - started)
            if (left <= 0) return false
            tick(minOf(left, 250L))
        }
        return true
    }

    /**
     * Moves every DSH activity that comes to the front to the back of its task, until the app
     * underneath owns focus (or [timeoutMs] passes). Returns true when no DSH activity is resumed
     * at the end. State survives: the panel / main screen are only backgrounded, never finished.
     *
     * A QuickActivity and MainActivity can live in different tasks; hiding one may reveal the
     * other, so the loop repeats. Both are our own UI, never the target app.
     */
    suspend fun hideForScreenAction(timeoutMs: Long = 1_500): Boolean {
        val until = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < until) {
            val activity = resumed.get()?.get() ?: return true
            if (activity.isFinishing || activity.isDestroyed) {
                resumed.compareAndSet(resumed.get(), null)
                continue
            }
            withContext(Dispatchers.Main) { activity.moveTaskToBack(true) }
            val settleUntil = minOf(until, SystemClock.elapsedRealtime() + 400)
            while (SystemClock.elapsedRealtime() < settleUntil) {
                val now = resumed.get()?.get()
                if (now == null || now !== activity) break
                delay(20)
            }
            if (!isForeground()) return true
        }
        return !isForeground()
    }
}

/** Pure boundary arithmetic for deferring a card until the user's input is done. */
object InputBoundary {
    /** No keystroke for this long while the composer stays focused counts as input finished. */
    const val IDLE_MS = 4_000L
    /** Upper bound on the defer, even if the user keeps typing without pause. */
    const val MAX_DEFER_MS = 12_000L

    fun remainingMs(now: Long, enteredAt: Long, lastEditAt: Long, focused: Boolean, draft: Boolean = false): Long {
        if (!focused && !draft) return 0L
        val age = (now - enteredAt).coerceAtLeast(0L)
        if (age >= MAX_DEFER_MS) return 0L
        // An unsent draft without focus has no keystroke silence: wait for send/clear or the cap.
        if (!focused) return MAX_DEFER_MS - age
        val idle = (now - lastEditAt).coerceAtLeast(0L)
        if (idle >= IDLE_MS) return 0L
        return minOf(IDLE_MS - idle, MAX_DEFER_MS - age)
    }
}
