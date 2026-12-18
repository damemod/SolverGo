package io.github.jackwener.dsh.core.designsystem

import androidx.compose.ui.text.AnnotatedString
import com.mikepenz.markdown.utils.getUnescapedTextInNode
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode

/**
 * mikepenz 0.46.0 renders no HTML: an inline `<tag>` token is silently dropped by the annotator
 * (text looks transparent) and a standalone `<tag>` block becomes an empty padded ("black") gap.
 * Both carry their literal source — e.g. the redaction placeholder `<redacted>` — so show that
 * source as plain text.
 *
 * Single whitelist shared by both rendering paths so they cannot drift:
 * - [MarkdownTokenTypes.HTML_TAG]: every inline open/close/comment/PI/declaration/CDATA tag
 *   (lexer produces one token for all of them, see markdown.flex HTML_TAG).
 * - [MarkdownElementTypes.HTML_BLOCK]: a standalone block whose children are raw content + EOL.
 * - [MarkdownTokenTypes.HTML_BLOCK_CONTENT]: the raw-content token inside an HTML_BLOCK. Normally
 *   covered by the block branch, but listed here so a custom-fallback recursion or a future parser
 *   change cannot silently drop it.
 *
 * Only the node's own text is appended. HTML is never parsed, rendered, fetched or executed:
 * no tag interpretation, no link/image loading, no script. Redaction placeholders stay visible
 * and no HTML injection surface is introduced.
 */
internal fun htmlText(content: String, child: ASTNode): String? =
    when (child.type) {
        MarkdownTokenTypes.HTML_TAG,
        MarkdownTokenTypes.HTML_BLOCK_CONTENT,
        MarkdownElementTypes.HTML_BLOCK -> child.getUnescapedTextInNode(content)
        else -> null
    }

/** Annotator adapter: append the literal source and consume the child. */
internal fun AnnotatedString.Builder.annotateHtml(content: String, child: ASTNode): Boolean {
    val literal = htmlText(content, child) ?: return false
    append(literal)
    return true
}
