package io.github.jackwener.dsh.feature.document

import io.github.jackwener.dsh.core.data.decodeDocPositions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DocRoutingTest {
    @Test fun routesWhitelistedRemoteAndBinary() {
        assertEquals(DocRouting.Route.BuiltIn, DocRouting.route("/sdcard/a.md"))
        assertEquals(DocRouting.Route.BuiltIn, DocRouting.route("/sdcard/report.pdf"))
        assertEquals(DocRouting.Route.BuiltIn, DocRouting.route("/sdcard/notes.bin", mime = "text/plain"))
        assertEquals(DocRouting.Route.SystemViewer, DocRouting.route("/sdcard/video.mp4"))
        assertEquals(DocRouting.Route.SystemViewer, DocRouting.route("/sdcard/scan.jpg"))
        assertEquals(DocRouting.Route.Remote, DocRouting.route("C:\\work\\a.md", isRemote = true))
        assertEquals(DocRouting.Route.Remote, DocRouting.route("C:\\work\\a.mp4", isRemote = true))
    }

    @Test fun mapsDocTextBudgetNotesWithoutExposingInternals() {
        assertEquals(DocRouting.Notice.MorePages, DocRouting.notice("PDF, 48 page(s), showing pages 1-20; more pages: use pages=\"21-40\""))
        assertEquals(DocRouting.Notice.NoTextLayer, DocRouting.notice("PDF, 3 page(s), showing pages 1-3 — no text layer (a scanned PDF)"))
        assertEquals(DocRouting.Notice.Encrypted, DocRouting.notice("This PDF is password-protected or encrypted; it cannot be read."))
        assertEquals(DocRouting.Notice.TextLimit, DocRouting.notice("text limit"))
        assertEquals(DocRouting.Notice.None, DocRouting.notice("Word document"))
    }

    @Test fun buildsOutlineAndSearchesLines() {
        val md = listOf("# Title", "intro", "## Section", "body", "plain")
        assertEquals(listOf("Title", "Section"), DocRouting.outline(md).map { it.label })
        val code = listOf("package x", "fun main() {}", "class Foo", "println()")
        assertEquals(listOf("fun main() {}", "class Foo"), DocRouting.outline(code).map { it.label })
        assertEquals(listOf("1–80", "81–160", "161–240", "241–300"), DocRouting.outline(List(300) { "line $it" }).map { it.label })
        assertEquals(listOf(1), DocRouting.search(md, "TITLE"))
        assertEquals(listOf(1, 4), DocRouting.search(listOf("Title", "intro", "## Section", "a TITLE", "plain"), "title"))
        assertEquals(emptyList<Int>(), DocRouting.search(md, "  "))
    }

    @Test fun pdfWindowBatchesTwentyPages() {
        assertEquals(1 to 20, DocRouting.pdfWindow(1, 48))
        assertEquals(1 to 20, DocRouting.pdfWindow(20, 48))
        assertEquals(21 to 40, DocRouting.pdfWindow(21, 48))
        assertEquals(41 to 48, DocRouting.pdfWindow(41, 48))
    }

    @Test fun readsOnlyBoundedTextAndDecodesPositions() {
        val f = File.createTempFile("doc-route", ".txt").apply { writeText("hello\nworld") }
        try {
            assertEquals("hello\nworld" to "", DocRouting.readText(f))
        } finally { f.delete() }
        assertEquals(mapOf("/a" to 12, "/b" to 0), decodeDocPositions("{\"/a\":12,\"/b\":0}"))
        assertTrue(decodeDocPositions("{broken").isEmpty())
    }
}
