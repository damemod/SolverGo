package io.github.jackwener.dsh.core.capability

import javax.inject.Inject
import javax.inject.Singleton

/**
 * Separate quota for coordinate/OCR fallback actions, which are blind taps without a structural
 * element id. Structured `screen_*` actions on element ids never touch this gate.
 */
@Singleton
class CoordinateGate @Inject constructor() {
    private val times = ArrayDeque<Long>()

    @Synchronized fun admit(now: Long): Boolean {
        while (times.isNotEmpty() && now - times.first() >= WINDOW_MS) times.removeFirst()
        if (times.size >= MAX_PER_WINDOW || (times.isNotEmpty() && now - times.last() < MIN_INTERVAL_MS)) return false
        times.addLast(now)
        return true
    }

    @Synchronized fun reset() = times.clear()

    companion object {
        const val WINDOW_MS = 60_000L
        const val MAX_PER_WINDOW = 12
        const val MIN_INTERVAL_MS = 350L
    }
}
