package io.github.jackwener.dsh.service

import android.content.Context
import io.github.jackwener.dsh.core.session.InvisibleText
import io.github.jackwener.dsh.core.session.Projector
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.ToolState
import io.github.jackwener.dsh.core.session.Turn
import io.github.jackwener.dsh.core.session.TurnStatus
import io.github.jackwener.dsh.feature.conversation.ToolPresentation
import java.util.Locale

/**
 * Projects the same turn blocks as the conversation into the small window's step digest.
 * No new events or persistence: every line is traceable to a tool call already visible in the
 * process fold, and the title comes from the session's own title (never invented).
 */
internal object MiniStatusProjection {
    private const val MAX_TITLE = 28
    private const val MAX_STEP_CHARS = 42

    fun title(live: SessionLive): String {
        val candidate = live.title.ifBlank { null }
            ?: Projector.conversation(live.events, live.running).turns.lastOrNull()?.user?.text
        val line = candidate?.lineSequence()?.map { InvisibleText.strip(it).trim() }
            ?.firstOrNull { it.isNotBlank() }?.replace("\\", "")?.trim()
            ?: return ""
        return if (line.length <= MAX_TITLE) line else line.take(MAX_TITLE - 1).trimEnd() + "…"
    }

    /** mm:ss from the turn's own start, capped at 60:00+ so a status line never wraps. */
    fun elapsed(startedAt: Long?, now: Long = System.currentTimeMillis()): String? {
        if (startedAt == null) return null
        val sec = ((now - startedAt) / 1000).coerceAtLeast(0)
        return if (sec >= 3600) "60:00+" else String.format(Locale.US, "%d:%02d", sec / 60, sec % 60)
    }

    fun steps(context: Context, live: SessionLive): List<MiniWindowView.StepLine> {
        val turns = Projector.conversation(live.events, live.running).turns
        val turn: Turn = turns.lastOrNull { it.status == TurnStatus.Running } ?: turns.lastOrNull() ?: return emptyList()
        val tools = turn.blocks.filterIsInstance<io.github.jackwener.dsh.core.session.Block.Tool>().takeLast(MiniWindowView.MAX_STEPS)
        return tools.map { t ->
            val name = context.getString(ToolPresentation.info(t.name).title)
            val detail = ToolPresentation.summary(context, t)?.lineSequence()?.firstOrNull()?.take(MAX_STEP_CHARS)
            val label = listOfNotNull(name, detail).joinToString(" · ")
            val failed = t.state == ToolState.Error || t.state == ToolState.Rejected || t.state == ToolState.Stopped
            val text = if (failed) "$label !" else label
            MiniWindowView.StepLine(text = text, done = t.state == ToolState.Done, current = t.state == ToolState.Running)
        }
    }
}
