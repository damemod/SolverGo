package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.StateFlow
import io.github.jackwener.dsh.core.designsystem.ChatImage
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshMarkdown
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.LocalImageScope
import io.github.jackwener.dsh.core.session.AttachmentImage
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.MarkdownImages
import io.github.jackwener.dsh.core.session.MdImage
import io.github.jackwener.dsh.core.session.ReplyPart
import io.github.jackwener.dsh.core.session.LiveDraft

/**
 * An assistant message (#102): its markdown with the images it links shown as images where they stand,
 * then the image blocks it carried. [selectable]: the text can be selected (the closing reply).
 */
@Composable
fun AssistantText(b: Block.Text, selectable: Boolean) {
    val parts = remember(b.text) { MarkdownImages.split(b.text) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        parts.forEach { p ->
            when (p) {
                is ReplyPart.Markdown -> if (selectable) SelectionContainer { DshMarkdown(p.text) } else DshMarkdown(p.text)
                is ReplyPart.Images -> LinkedImages(p.images)
            }
        }
        if (b.images.isNotEmpty()) AttachmentImages(b.images)
    }
}

/**
 * In-flight assistant text streamed before the durable `assistant/message` lands. Collects the
 * isolated draft flow here so a delta recomposes only this preview, never the conversation list.
 * Plain text on purpose: markdown splitting over the whole growing prefix on every delta is
 * quadratic; the settled reply renders through [AssistantText].
 */
@Composable
fun LiveAssistantPreview(draftFlow: StateFlow<LiveDraft?>, paused: Boolean, onContentRevision: () -> Unit) {
    val draft by draftFlow.collectAsStateWithLifecycle()
    // Freeze the preview during an active bottom over-scroll drag: the elastic stretch stays
    // alive, while growing text no longer forces remeasurement of a stretched LazyColumn.
    var frozen by remember { mutableStateOf<LiveDraft?>(null) }
    LaunchedEffect(draft, paused) {
        if (!paused) {
            frozen = draft
            if (draft != null) onContentRevision()
        }
    }
    val shown = if (paused) frozen else draft
    val visible = shown?.text?.ifBlank { null }
    if (visible != null) {
        Text(visible, Modifier.onSizeChanged { onContentRevision() },
            style = DshType.s14m.copy(lineHeight = DshType.base16.lineHeight), color = Dsh.colors.labelPrimary)
    } else if (!shown?.reasoning.isNullOrBlank()) {
        Text(shown!!.reasoning.trim(), Modifier.onSizeChanged { onContentRevision() },
            style = DshType.xs13, color = Dsh.colors.labelTertiary)
    }
}

/** Markdown images; one alone is shown large, several share a wrapping row. */
@Composable
private fun LinkedImages(images: List<MdImage>) {
    val scope = LocalImageScope.current
    if (images.size == 1) {
        val i = images.single()
        ChatImage(remember(i.url, scope) { scope.resolve(i.url) }, i.alt)
        return
    }
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        images.forEach { i -> ChatImage(remember(i.url, scope) { scope.resolve(i.url) }, i.alt, maxWidth = 240.dp, maxHeight = 180.dp) }
    }
}

/** dsh attachment images (a tool's result, a message's image blocks, the user's own), in a wrapping row. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AttachmentImages(images: List<AttachmentImage>, modifier: Modifier = Modifier, maxHeight: Dp = 240.dp, end: Boolean = false) {
    val scope = LocalImageScope.current
    val single = images.size == 1
    FlowRow(modifier, horizontalArrangement = Arrangement.spacedBy(6.dp, if (end) Alignment.End else Alignment.Start),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        images.forEach { a ->
            ChatImage(remember(a, scope) { scope.resolve(a) }, a.name, pixels = a.width to a.height,
                maxWidth = if (single) Dp.Infinity else 240.dp, maxHeight = if (single) maxHeight else minOf(maxHeight, 180.dp))
        }
    }
}
