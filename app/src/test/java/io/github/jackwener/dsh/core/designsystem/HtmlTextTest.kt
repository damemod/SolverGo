package io.github.jackwener.dsh.core.designsystem

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import com.mikepenz.markdown.annotator.DefaultAnnotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.model.markdownAnnotator
import com.mikepenz.markdown.model.markdownAnnotatorConfig
import io.github.jackwener.dsh.core.session.DshFlavour
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.ASTNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * An HTML tag in a message must survive as literal text. The GFM flavour parses `key=<redacted>`
 * as an inline HTML_TAG token and a standalone `<redacted>` line as an HTML_BLOCK element;
 * mikepenz renders neither, so without the fix the text vanishes or leaves an empty block.
 */
class HtmlTextTest {

    private fun tree(markdown: String): ASTNode = DshFlavour.parser.buildMarkdownTreeFromString(markdown)

    private fun collect(root: ASTNode, typeName: String): List<ASTNode> {
        val out = mutableListOf<ASTNode>()
        fun visit(n: ASTNode) {
            if (n.type.name == typeName) out += n
            n.children.forEach(::visit)
        }
        visit(root)
        return out
    }

    @Test fun `inline HTML tag is shown verbatim by the real annotator`() {
        val text = "key=<redacted> end"
        val settings = DefaultAnnotatorSettings(
            TextLinkStyles(), SpanStyle(),
            markdownAnnotator(markdownAnnotatorConfig()) { content, child -> annotateHtml(content, child) },
            highlightSpanStyle = SpanStyle(),
        )
        val paragraph = collect(tree(text), MarkdownElementTypes.PARAGRAPH.name).first()
        val shown = buildAnnotatedString { buildMarkdownAnnotatedString(text, paragraph, settings) }.text
        assertTrue("expected literal <redacted> in [$shown]", shown.contains("<redacted>"))
    }

    @Test fun `htmlText recognizes an inline HTML tag and consumes it`() {
        val text = "key=<redacted> end"
        val node = collect(tree(text), MarkdownTokenTypes.HTML_TAG.name).firstOrNull()
        assertNotNull("expected an inline HTML_TAG node", node)
        assertEquals("<redacted>", htmlText(text, node!!))
        assertEquals("<redacted>", buildAnnotatedString { assertTrue(annotateHtml(text, node)) }.text)
    }

    @Test fun `htmlText recognizes a standalone HTML block and returns its source`() {
        val text = "<redacted>"
        val node = collect(tree(text), MarkdownElementTypes.HTML_BLOCK.name).firstOrNull()
        assertNotNull("expected an HTML_BLOCK node for a standalone tag", node)
        assertTrue(htmlText(text, node!!)!!.contains("<redacted>"))
    }

    @Test fun `non-HTML nodes are left to the renderer`() {
        val text = "plain text"
        val textNode = collect(tree(text), MarkdownTokenTypes.TEXT.name).first()
        assertEquals(null, htmlText(text, textNode))
    }
}
