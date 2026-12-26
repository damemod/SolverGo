package io.github.jackwener.dsh.service

/**
 * Floating-ball interaction state, kept pure so gesture semantics are testable without a device.
 *
 * Synthesised from several patterns: press-and-hold confirmation (dsh-Go hold-to-stop),
 * progressive disclosure from a dot to a status line to a panel (Live Activities / Dynamic Island),
 * and edge-docked bubbles that never take focus. One rule governs all clicks:
 * tap → open, drag → snap, hold while running → stop-and-hold, hold when idle → voice.
 */
internal class BallGesture(
    private val armMs: Long = ARM_MS,
    private val fillMs: Long = FILL_MS,
) {
    enum class State { Idle, Pressed, Filling, Fired, Dragging }
    enum class Release { Tap, Cancelled, Drag, Stop, Stopped, Voice, None }

    var state: State = State.Idle
        private set
    private var downAt = 0L

    fun down(now: Long, canStop: Boolean) {
        state = if (canStop) State.Pressed else State.Idle
        downAt = now
    }

    /** Moving past the touch slop converts any hold into a drag, never a stop or a tap. */
    fun moved() {
        if (state != State.Fired) state = State.Dragging
    }

    /** True exactly once at the moment a running task should be stopped. */
    fun tick(now: Long): Boolean {
        if (state != State.Pressed && state != State.Filling) return false
        val held = now - downAt
        if (held >= armMs + fillMs) { state = State.Fired; return true }
        if (held >= armMs) state = State.Filling
        return false
    }

    /** 0–1 hold progress for the ring; 0 until the hold is armed. */
    fun progress(now: Long): Float = when (state) {
        State.Pressed, State.Filling -> ((now - downAt - armMs).toFloat() / fillMs).coerceIn(0f, 1f)
        State.Fired -> 1f
        else -> 0f
    }

    /** When [tick] next changes state, or null when nothing is armed. */
    fun nextAt(): Long? = when (state) {
        State.Pressed -> downAt + armMs
        State.Filling -> downAt + armMs + fillMs
        else -> null
    }

    /** [canStop] selects hold-to-stop over the idle long-press voice shortcut. */
    fun up(now: Long, canStop: Boolean): Release {
        val closedNow = tick(now)
        val r = when (state) {
            State.Pressed -> if (canStop) Release.Tap else Release.Voice
            State.Filling -> Release.Cancelled
            State.Dragging -> Release.Drag
            State.Fired -> if (closedNow) Release.Stop else Release.Stopped
            State.Idle -> if (canStop || now - downAt < VOICE_MS) Release.Tap else Release.Voice
        }
        state = State.Idle
        return r
    }

    fun cancel() { state = State.Idle }

    companion object {
        /** Prompt feedback below the system 400 ms long-press timeout. */
        const val ARM_MS = 300L
        /** About a second from touch to stop: deliberate, yet faster than a confirmation dialog. */
        const val FILL_MS = 700L
        const val VOICE_MS = 500L
        /** Movement beyond this cancels a tap/hold and becomes a drag. */
        const val SLOP_PX = 12
        /** A deliberate horizontal fling moves the ball to the opposite edge. */
        const val FLING_PX_PER_S = 900f

        /**
         * Target edge after a drop: a fast fling toward the other side wins over the current half;
         * null keeps the nearest-edge default.
         */
        fun flingSide(x: Int, window: Int, screenW: Int, velocityX: Float): Boolean? = when {
            velocityX < -FLING_PX_PER_S && x + window / 2 >= screenW / 2 -> false
            velocityX > FLING_PX_PER_S && x + window / 2 < screenW / 2 -> true
            else -> null
        }
    }
}
