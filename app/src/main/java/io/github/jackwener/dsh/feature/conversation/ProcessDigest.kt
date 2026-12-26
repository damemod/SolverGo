package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.ToolState
import io.github.jackwener.dsh.core.session.Turn

/**
 * SolverGo's audit-first account of a settled turn's hidden process ("结论在外、证据在内、风险醒目").
 * Pure projection from the turn's own blocks: no new events, no model context, no persistence.
 * Steps and outcome count let the user judge what was done without opening the process; alerts
 * surface errors and refusals even while the process is folded.
 */
data class ProcessDigest(val steps: Int, val results: Int, val alerts: Int) {
    val risky: Boolean get() = alerts > 0

    companion object {
        fun of(turn: Turn, outcomes: List<Block.Tool>): ProcessDigest {
            val tools = turn.process.filterIsInstance<Block.Tool>()
            val thoughts = turn.process.count { it is Block.Reasoning }
            val alerts = tools.count { it.state == ToolState.Error || it.state == ToolState.Rejected } +
                if (turn.error != null) 1 else 0
            return ProcessDigest(steps = tools.size + thoughts, results = outcomes.size, alerts = alerts)
        }
    }
}
