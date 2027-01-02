package io.github.jackwener.dsh.core.trigger

/**
 * Why「立即运行一次」(FIX2) may not run right now. Pure data — the caller (rule screen) maps each
 * to one honest reason and, while the list is non-empty, records nothing and calls no action.
 */
sealed interface RunBlocker {
    /** The rule is switched off (or missing/unparseable — nothing runnable exists). */
    data object Disabled : RunBlocker
    /** Global automation pause is on. */
    data object Paused : RunBlocker
    /** Shadow mode records runs instead of executing them. */
    data object Shadow : RunBlocker
    /** This rule's observe mode records runs instead of executing them. */
    data object Observe : RunBlocker
    /** The rule's daily limit is reached. */
    data object DailyLimit : RunBlocker
    /** The rule's conditions do not hold right now. */
    data object Conditions : RunBlocker
    /** Missing permissions or system services; [missing] carries the concrete items. */
    data class MissingPrereq(val missing: List<String>) : RunBlocker
    /** A run of this rule is already in progress (the shared gate keeps runs serial). */
    data object Running : RunBlocker
}

/** The blocker check behind the rule screen's run-once entry; stable order for the reason list. */
fun computeRunBlockers(
    enabled: Boolean,
    paused: Boolean,
    shadowMode: Boolean,
    observe: Boolean,
    dailyLimit: Int,
    runsInLastDay: Int,
    conditionsHold: Boolean,
    missingPrerequisites: List<String>,
    ruleRunning: Boolean,
): List<RunBlocker> = buildList {
    if (!enabled) add(RunBlocker.Disabled)
    if (paused) add(RunBlocker.Paused)
    if (shadowMode) add(RunBlocker.Shadow)
    if (observe) add(RunBlocker.Observe)
    if (dailyLimit > 0 && runsInLastDay >= dailyLimit) add(RunBlocker.DailyLimit)
    if (!conditionsHold) add(RunBlocker.Conditions)
    if (missingPrerequisites.isNotEmpty()) add(RunBlocker.MissingPrereq(missingPrerequisites))
    if (ruleRunning) add(RunBlocker.Running)
}
