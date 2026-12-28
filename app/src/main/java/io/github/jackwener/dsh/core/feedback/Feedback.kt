package io.github.jackwener.dsh.core.feedback

import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.platform.AppVisibility
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

/**
 * App-wide touch and sound feedback.
 *
 * A press is felt, not heard: the touch channel is a light haptic on every button, while the
 * sound channel carries only what changes (sent, started, stepped, landed, failed, needs you).
 * The tones live in `res/raw` (made by `tools/make_feedback_sounds.py`), play on the media stream
 * so the volume keys set them while DSH is in front, stay quiet on vibrate / silent or any Do Not
 * Disturb, stay quiet while DSH is in the background (the notification already speaks there), and
 * thin themselves out: a minimum gap per cue, a longer gap for cues that repeat in a burst, and no
 * step ticks while the user is touching the screen. Each channel has a switch in 设置 → 外观.
 */
object Feedback {
    enum class Cue { Send, Start, Step, Done, Error, Ask }

    /** Mirrors the two settings switches. */
    @Volatile var sound: Boolean = true
    @Volatile var haptic: Boolean = true

    /** Tones are mastered to -16…-25 dBFS peak; playback keeps them there. */
    private const val GAIN = 1f
    private const val LATE_MS = 300L
    private const val SYSTEM_TTL_MS = 800L
    private const val BURST_QUIET_MS = 8000L
    private const val INTERACT_QUIET_MS = 1500L
    private val GAP_MS = mapOf(
        Cue.Send to 300L, Cue.Start to 300L, Cue.Step to 1200L,
        Cue.Done to 500L, Cue.Error to 500L, Cue.Ask to 500L,
    )

    private var app: Context? = null
    private var pool: SoundPool? = null
    private val ids = ConcurrentHashMap<Cue, Int>()
    private val ready: MutableSet<Int> = Collections.newSetFromMap(ConcurrentHashMap<Int, Boolean>())
    private val wanted = ConcurrentHashMap<Int, Pair<Cue, Long>>()
    private val lastAt = ConcurrentHashMap<Cue, Long>()
    private val burst = ConcurrentHashMap<Cue, Int>()
    /** When the user last touched a control, so step ticks stay out of their way. */
    @Volatile private var lastInteractionAt = 0L
    private var systemCheckedAt = 0L
    private var systemAudible = false

    private fun res(cue: Cue): Int = when (cue) {
        Cue.Send -> R.raw.sfx_send
        Cue.Start -> R.raw.sfx_start
        Cue.Step -> R.raw.sfx_step
        Cue.Done -> R.raw.sfx_done
        Cue.Error -> R.raw.sfx_error
        Cue.Ask -> R.raw.sfx_ask
    }

    /** The rate limit that keeps repeated cues from becoming noise. */
    internal fun allow(gapMs: Long, now: Long, last: Long): Boolean = last == 0L || now - last >= gapMs

    /** Within a burst, the same cue backs off: 1×, 2×, 4× its base gap. */
    internal fun gapFor(baseMs: Long, played: Int): Long = baseMs shl played.coerceIn(0, 2)

    fun install(context: Context) {
        if (pool != null) return
        val c = context.applicationContext
        app = c
        pool = runCatching {
            SoundPool.Builder().setMaxStreams(4)
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build())
                .build()
                .also { p ->
                    p.setOnLoadCompleteListener { player, id, status ->
                        if (status != 0) return@setOnLoadCompleteListener
                        ready.add(id)
                        // A cue asked for while it was still decoding may still be in time.
                        val want = wanted.remove(id) ?: return@setOnLoadCompleteListener
                        if (SystemClock.uptimeMillis() - want.second <= LATE_MS) {
                            runCatching { player.play(id, GAIN, GAIN, 1, 0, 1f) }
                        }
                    }
                }
        }.getOrNull()
        Cue.entries.forEach { cue ->
            runCatching { pool?.load(c, res(cue), 1) }.getOrNull()?.takeIf { it > 0 }?.let { ids[cue] = it }
        }
    }

    /** Plays [cue] when the settings, the device state and the rate limit allow it. */
    fun play(cue: Cue) {
        if (!sound) return
        val c = app ?: return
        if (!AppVisibility.isForeground) return
        val now = SystemClock.uptimeMillis()
        if (!audible(c, now)) return
        val last = lastAt[cue] ?: 0L
        val played = if (now - last > BURST_QUIET_MS) 0 else (burst[cue] ?: 0)
        if (!allow(gapFor(GAP_MS[cue] ?: 0L, played), now, last)) return
        // A step tick between two of the user's own touches would only chatter.
        if (cue == Cue.Step && now - lastInteractionAt < INTERACT_QUIET_MS) return
        val id = ids[cue] ?: return
        if (id !in ready) {
            wanted[id] = cue to now
            return
        }
        lastAt[cue] = now
        burst[cue] = played + 1
        runCatching { pool?.play(id, GAIN, GAIN, 1, 0, 1f) }
    }

    /** A light press haptic; the system ignores it when haptic feedback is switched off. */
    fun haptic(view: View?, kind: Int = HapticFeedbackConstants.KEYBOARD_TAP) {
        lastInteractionAt = SystemClock.uptimeMillis()
        if (!haptic) return
        val v = view ?: return
        runCatching { v.performHapticFeedback(kind) }
    }

    private fun audible(c: Context, now: Long): Boolean {
        if (now - systemCheckedAt < SYSTEM_TTL_MS) return systemAudible
        val ringer = c.getSystemService(AudioManager::class.java)?.ringerMode == AudioManager.RINGER_MODE_NORMAL
        val zen = c.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter
            ?: NotificationManager.INTERRUPTION_FILTER_ALL
        systemAudible = ringer && zen <= NotificationManager.INTERRUPTION_FILTER_ALL
        systemCheckedAt = now
        return systemAudible
    }
}
