package io.github.jackwener.dsh.core.session

/**
 * Portable Markdown of one conversation (M6): user and assistant-visible text plus a compact
 * tool line per call. Thinking blocks, tool arguments and tool result bodies are deliberately
 * omitted: the export is for reading/backup, not for re-exposing raw device data or secrets.
 */
object SessionMarkdown {
    fun render(title: String, conversation: Conversation): String = buildString {
        append("# ").append(title.ifBlank { "Untitled" }).append("\n\n")
        conversation.turns.forEach { turn ->
            turn.user?.let { u ->
                append("## User\n\n")
                if (u.text.isNotBlank()) append(u.text.trim()).append("\n\n")
                if (u.images > 0 || u.files > 0) append("_Attachments: ${u.images} image(s), ${u.files} file(s)_\n\n")
            }
            val content = turn.blocks.filterNot { it is Block.Reasoning }
            if (content.isNotEmpty()) {
                append(if (turn.user == null) "## Assistant\n\n" else "### Assistant\n\n")
                content.forEach { block ->
                    when (block) {
                        is Block.Text -> if (block.text.isNotBlank()) append(block.text.trim()).append("\n\n")
                        is Block.Tool -> append("- Tool `").append(block.name).append("` · ").append(state(block.state)).append("\n")
                        is Block.Compaction -> append(if (block.failed) "_Context compaction failed_\n\n" else "_Context compacted (${block.count} messages, ${block.tokens} tokens)_\n\n")
                        is Block.Notice -> if (block.text.isNotBlank()) append("> ").append(block.text.trim()).append("\n\n")
                        is Block.Command -> if (!block.text.isNullOrBlank()) append("> ").append(block.text.trim()).append("\n\n")
                        is Block.Reasoning -> Unit
                    }
                }
                if (content.any { it is Block.Tool }) append("\n")
            }
            turn.error?.let { append("> Error: ").append(it.message.trim()).append("\n\n") }
        }
    }.trimEnd() + "\n"

    private fun state(state: ToolState): String = when (state) {
        ToolState.Running -> "running"
        ToolState.Done -> "done"
        ToolState.Error -> "error"
        ToolState.Rejected -> "rejected"
        ToolState.Stopped -> "stopped"
    }

    fun fileName(title: String): String {
        val safe = title.trim().replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").trim().take(40)
        return "${safe.ifBlank { "session" }}.md"
    }
}
