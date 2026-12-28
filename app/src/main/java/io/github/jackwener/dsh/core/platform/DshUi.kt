package io.github.jackwener.dsh.core.platform

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.SystemClock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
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
    private val userTyping = AtomicBoolean(false)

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
    val isUserTyping: Boolean get() = userTyping.get()

    fun setUserTyping(on: Boolean) { userTyping.set(on) }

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
