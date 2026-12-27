package io.github.jackwener.dsh.core.trigger

/**
 * `rule_runs.outcome` values that describe a run attempt rather than an execution. Skipped rows are
 * shown in rule history for explanation but never consume the daily limit.
 */
object RuleOutcome {
    const val SKIPPED_PREFIX = "skipped:"
    const val SKIPPED_PAUSED = "skipped:paused"
    const val SKIPPED_DAILY_LIMIT = "skipped:daily_limit"
    /** Manual dry run: records the check in history without executing the rule's action. */
    const val SKIPPED_DRY_RUN = "skipped:dry_run"

    fun isSkipped(outcome: String): Boolean = outcome.startsWith(SKIPPED_PREFIX)
}
