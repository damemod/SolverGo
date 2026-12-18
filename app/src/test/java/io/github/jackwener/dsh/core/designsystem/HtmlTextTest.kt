package io.github.jackwener.dsh.core.designsystem

import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import com.mikepenz.markdown.annotator.DefaultAnnotatorSettings
import com.mikepenz.markdown.annotator.buildMarkdownAnnotatedString
import com.mikepenz.markdown.model.markdownAnnotator
import com.mikepenz.markdown.model.markdownAnnotatorConfig
import io.github.jackwener.dsh.core.session.DshFlavour
import org.intellij.markdown.IElementType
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

    private fun collect(root: ASTNode, type: IElementType): List<ASTNode> {
        val out = mutableListOf<ASTNode>()
        fun visit(n: ASTNode) {
            if (n.type == type) out += n
            n.children.forEach(::visit)
        }
        visit(root)
        return out
    }

    private val htmlSettings = DefaultAnnotatorSettings(
        TextLinkStyles(), SpanStyle(),
        markdownAnnotator(markdownAnnotatorConfig()) { content, child -> annotateHtml(content, child) },
        highlightSpanStyle = SpanStyle(),
    )

    private fun shownParagraph(markdown: String): String {
        val paragraph = collect(tree(markdown), MarkdownElementTypes.PARAGRAPH).first()
        return buildAnnotatedString { buildMarkdownAnnotatedString(markdown, paragraph, htmlSettings) }.text
    }

    @Test fun `inline HTML tag is shown verbatim by the real annotator`() {
        val shown = shownParagraph("key=<redacted> end")
        assertTrue("expected literal <redacted> in [$shown]", shown.contains("<redacted>"))
    }

    @Test fun `every HTML node in a tree is covered by the single whitelist`() {
        // Inline tags, a standalone block and a multi-line block. For every node whose type is
        // in the whitelist htmlText must return its literal source; this guards the HTML_TAG/
        // HTML_BLOCK/HTML_BLOCK_CONTENT trio without depending on the parser's child layout.
        for (markdown in listOf("a <b>x</b> c", "<redacted>", "<div>\ntext\n</div>")) {
            val root = tree(markdown)
            val covered = listOf(
                MarkdownTokenTypes.HTML_TAG, MarkdownElementTypes.HTML_BLOCK,
                MarkdownTokenTypes.HTML_BLOCK_CONTENT,
            ).flatMap { collect(root, it) }
            assertTrue("expected at least one HTML node in [$markdown]", covered.isNotEmpty())
            covered.forEach { node ->
                val literal = htmlText(markdown, node)
                assertNotNull("whitelist must cover ${node.type}", literal)
                assertTrue("literal must be non-blank for ${node.type}", literal!!.isNotBlank())
            }
        }
    }

    @Test fun `htmlText consumes an inline HTML tag`() {
        val text = "key=<redacted> end"
        val node = collect(tree(text), MarkdownTokenTypes.HTML_TAG).firstOrNull()
        assertNotNull("expected an inline HTML_TAG node", node)
        assertEquals("<redacted>", htmlText(text, node!!))
        assertEquals("<redacted>", buildAnnotatedString { assertTrue(annotateHtml(text, node)) }.text)
    }

    @Test fun `htmlText recognizes a standalone HTML block and returns its source`() {
        val text = "<redacted>"
        val node = collect(tree(text), MarkdownElementTypes.HTML_BLOCK).firstOrNull()
        assertNotNull("expected an HTML_BLOCK node for a standalone tag", node)
        assertTrue(htmlText(text, node!!)!!.contains("<redacted>"))
    }

    @Test fun `non HTML nodes are left to the renderer`() {
        val text = "plain text"
        val textNode = collect(tree(text), MarkdownTokenTypes.TEXT).first()
        assertEquals(null, htmlText(text, textNode))
    }

    @Test fun `script and img markup stay literal with no execution surface`() {
        // Whatever the split into HTML_TAG vs HTML_BLOCK, no whitelisted node may turn markup into
        // a link/image or drop it. Asserting the literal source is present is the observable claim.
        for (markdown in listOf("a <script>alert(1)</script> b", "a <img src=x onerror=alert(1)> b")) {
            val shown = shownParagraph(markdown)
            assertTrue("expected literal markup in [$shown]", shown.contains("<script>") || shown.contains("<img"))
            val nodes = collect(tree(markdown), MarkdownTokenTypes.HTML_TAG)
            nodes.forEach { assertTrue(htmlText(markdown, it) != null) }
        }
    }
}
