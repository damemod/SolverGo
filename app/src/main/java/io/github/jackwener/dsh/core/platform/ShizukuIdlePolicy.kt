package io.github.jackwener.dsh.core.platform

/**
 * Idle reclaim policy for the Shizuku user-service binding.
 *
 * Shizuku hands DSH a shell user (uid 2000) through its own user service. Like the phone's adbd
 * channel (LocalAdb), that binding should not stay alive while DSH is not using it — a bound
 * user service keeps a privileged binder thread and a uid-2000 process around for as long as
 * nobody unbinds it.
 *
 * Why idle and not per-turn: starting the user service can take >10 s on slow phones
 * (ShizukuShell.service() waits up to 30 s for it). Unbinding at every turn end would make the
 * next turn pay that cost again, so the window here is measured in idle minutes, not turns.
 *
 * Kept free of Android imports so the decision is unit-testable on the JVM.
 */
object ShizukuIdlePolicy {
    /** Idle minutes accepted by the setting; anything outside is clamped. */
    const val MIN_MINUTES = 1
    const val MAX_MINUTES = 60

    /**
     * Default idle window. Deliberately longer than the adbd one (LocalAdb's default is 3 min):
     * a rebind can cost seconds, so the reclaim must not fire on a short pause between tool calls.
     */
    const val DEFAULT_MINUTES = 10

    /** Choices offered by the settings UI. */
    val MINUTE_CHOICES = listOf(5, 10, 30, 60)

    fun idleMillis(minutes: Int): Long = minutes.coerceIn(MIN_MINUTES, MAX_MINUTES) * 60_000L

    /**
     * May the idle timer unbind the user service? Only when a binding is actually held, and it
     * must be the exact one the timer was armed for — a timer armed for a binding that is already
     * gone must not unbind a newer one.
     */
    fun mayReclaim(holdingBinding: Boolean): Boolean = holdingBinding

    /**
     * A command is still running (or just finished inside the grace window): never unbind underneath
     * it. Mirrors LocalAdb's in-flight bookkeeping so a long `adb_shell`-style call cannot have its
     * channel torn down mid-flight.
     */
    fun busy(inFlight: Int): Boolean = inFlight > 0
}
