package io.github.jackwener.dsh.feature.conversation

import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.ToolState

/**
 * F-12: a pure, streaming-friendly account of a consecutive batch of tool calls.
 * Progress and exceptions are visible on the folded group header; original events stay intact.
 */
data class BatchProgress(val total: Int, val done: Int, val alerts: Int, val running: Int) {
    val settled: Int get() = done + alerts
    val complete: Boolean get() = total > 0 && running == 0 && settled == total && alerts == 0

    companion object {
        fun of(tools: List<Block.Tool>): BatchProgress {
            var done = 0
            var alerts = 0
            var running = 0
            tools.forEach { t ->
                when (t.state) {
                    ToolState.Done -> done++
                    ToolState.Error, ToolState.Rejected, ToolState.Stopped -> alerts++
                    ToolState.Running -> running++
                }
            }
            return BatchProgress(tools.size, done, alerts, running)
        }
    }
}
