package io.github.jackwener.dsh.core.designsystem

import androidx.compose.ui.text.AnnotatedString
import com.mikepenz.markdown.utils.getUnescapedTextInNode
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode

/**
 * mikepenz's Compose renderer has no HTML support: an inline [MarkdownTokenTypes.HTML_TAG] is
 * silently dropped (text looks transparent) and a top-level [MarkdownElementTypes.HTML_BLOCK]
 * renders as an empty padded gap (a black block). Both nodes carry their literal source — e.g. a
 * redaction placeholder such as `<redacted>` — so show that source as plain text.
 *
 * We only ever append the node's own text. HTML is never parsed, rendered, fetched or executed:
 * no tag interpretation, no link/image loading, no script. Redaction placeholders stay visible
 * and no HTML injection surface is introduced.
 *
 * This is the single rule shared by the inline (annotator) and block (custom component) paths.
 * Returns null for every other node so callers fall back to the renderer's default handling.
 */
internal fun htmlText(content: String, child: ASTNode): String? =
    when (child.type) {
        MarkdownTokenTypes.HTML_TAG, MarkdownElementTypes.HTML_BLOCK -> child.getUnescapedTextInNode(content)
        else -> null
    }

/** Annotator adapter for inline HTML: consume the child after appending its literal source. */
internal fun AnnotatedString.Builder.annotateHtml(content: String, child: ASTNode): Boolean {
    val literal = htmlText(content, child) ?: return false
    append(literal)
    return true
}
