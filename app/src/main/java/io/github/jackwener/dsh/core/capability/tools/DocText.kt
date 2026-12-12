package io.github.jackwener.dsh.core.capability.tools

import android.content.Context
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.io.InputStream
import java.util.zip.ZipFile
import kotlin.math.min

/** Text extraction for documents file_read cannot show as plain text: PDF (pdfbox-android), docx, xlsx, pptx. */
object DocText {
    class Extracted(val text: String, val note: String)

    @Volatile private var pdfReady = false

    // P0′-SEC T0-2: hard budgets against decompression bombs / regex backtracking OOM.
    /** Max uncompressed bytes read from a single zip entry. */
    private const val MAX_ENTRY_BYTES = 8 * 1024 * 1024
    /** Max total uncompressed bytes across all entries of one document. */
    private const val MAX_DOC_BYTES = 24 * 1024 * 1024
    /** Max number of zip entries actually decompressed. */
    private const val MAX_ENTRIES = 256
    /** Max extracted characters returned to the model. */
    private const val MAX_TEXT_CHARS = 200_000
    /** Max pages rendered from one PDF in a single call. */
    private const val MAX_PDF_PAGES_PER_CALL = 20

    /** Read at most [limit] bytes; never call readBytes() on an untrusted entry. */
    private fun InputStream.readBounded(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(min(limit, 8192))
        val buf = ByteArray(8192)
        var total = 0
        while (total < limit) {
            val n = read(buf, 0, min(buf.size, limit - total))
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    /** PDF text of pages [from]..[to] (1-based, inclusive; clamped). */
    fun pdf(context: Context, file: File, from: Int, to: Int): Extracted {
        if (!pdfReady) { PDFBoxResourceLoader.init(context.applicationContext); pdfReady = true }
        val doc = try { PDDocument.load(file) } catch (e: Throwable) {
            val encrypted = e.javaClass.simpleName.contains("Password") || e is NoClassDefFoundError || e.message?.contains("encrypt", true) == true
            throw IllegalStateException(if (encrypted) "This PDF is password-protected or encrypted; it cannot be read." else "Cannot open this PDF: ${e.message}")
        }
        doc.use {
            val n = it.numberOfPages
            val a = from.coerceIn(1, maxOf(n, 1))
            // P0′-SEC T0-2: never strip an unbounded page range in one call.
            val b = min(to.coerceIn(a, maxOf(n, 1)), a + MAX_PDF_PAGES_PER_CALL - 1)
            val text = PDFTextStripper().apply { startPage = a; endPage = b; sortByPosition = true }
                .getText(it).trim().take(MAX_TEXT_CHARS)
            val more = if (b < n) "; more pages: use pages=\"${b + 1}-${minOf(n, b + MAX_PDF_PAGES_PER_CALL)}\"" else ""
            val scanned = if (text.isBlank()) " — no text layer (a scanned PDF); use screen tools on a viewer or ask the user" else ""
            return Extracted(text, "PDF, $n page(s), showing pages $a-$b$more$scanned")
        }
    }

    /** Word / Excel / PowerPoint (Office Open XML) text, or null for other formats. */
    fun office(file: File): Extracted? {
        val ext = file.extension.lowercase()
        if (ext !in setOf("docx", "xlsx", "pptx")) return null
        ZipFile(file).use { zip ->
            // P0′-SEC T0-2: bounded, cumulative entry reads. A decompression bomb cannot OOM the app.
            var budget = MAX_DOC_BYTES
            var entriesRead = 0
            fun entry(name: String): String {
                val e = zip.getEntry(name) ?: return ""
                if (e.size > MAX_ENTRY_BYTES || budget <= 0 || entriesRead >= MAX_ENTRIES) return ""
                val cap = minOf(e.size.toInt().coerceAtMost(MAX_ENTRY_BYTES), budget)
                return zip.getInputStream(e).use { it.readBounded(cap).toString(Charsets.UTF_8) }
                    .also { budget -= cap; entriesRead += 1 }
            }
            return when (ext) {
                "docx" -> Extracted(xmlText(entry("word/document.xml"), paragraph = "</w:p>", tab = "<w:tab/>"), "Word document")
                "pptx" -> {
                    val slides = zip.entries().asSequence().map { it.name }.filter { it.matches(Regex("ppt/slides/slide\\d+\\.xml")) }
                        .sortedBy { it.filter(Char::isDigit).toIntOrNull() ?: 0 }.take(MAX_ENTRIES).toList()
                    Extracted(slides.mapIndexed { i, s -> "--- slide ${i + 1} ---\n" + xmlText(entry(s), paragraph = "</a:p>") }.joinToString("\n"),
                        "PowerPoint, ${slides.size} slide(s)")
                }
                else -> {
                    val shared = Regex("<si>(.*?)</si>", RegexOption.DOT_MATCHES_ALL).findAll(entry("xl/sharedStrings.xml"))
                        .map { m -> Regex("<t[^>]*>(.*?)</t>", RegexOption.DOT_MATCHES_ALL).findAll(m.groupValues[1]).joinToString("") { unescape(it.groupValues[1]) } }.toList()
                    val sheets = zip.entries().asSequence().map { it.name }.filter { it.matches(Regex("xl/worksheets/sheet\\d+\\.xml")) }
                        .sortedBy { it.filter(Char::isDigit).toIntOrNull() ?: 0 }.take(MAX_ENTRIES).toList()
                    val out = StringBuilder()
                    sheets.forEachIndexed { i, s ->
                        out.append("--- sheet ${i + 1} ---\n")
                        Regex("<row[^>]*>(.*?)</row>", RegexOption.DOT_MATCHES_ALL).findAll(entry(s)).forEach { row ->
                            val cells = Regex("<c ([^>]*?)(?:/>|>(.*?)</c>)", RegexOption.DOT_MATCHES_ALL).findAll(row.groupValues[1]).map { c ->
                                val attrs = c.groupValues[1]; val body = c.groupValues[2]
                                val v = Regex("<v>(.*?)</v>").find(body)?.groupValues?.get(1)
                                when {
                                    "t=\"s\"" in attrs -> v?.toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
                                    "t=\"inlineStr\"" in attrs -> Regex("<t[^>]*>(.*?)</t>").findAll(body).joinToString("") { unescape(it.groupValues[1]) }
                                    else -> v?.let(::unescape) ?: ""
                                }
                            }.toList()
                            if (cells.any { it.isNotBlank() }) out.append(cells.joinToString("\t")).append('\n')
                        }
                    }
                    Extracted(out.toString(), "Excel, ${sheets.size} sheet(s) (tab-separated; formulas shown as their last values)")
                }
            }
        }
    }

    private fun xmlText(xml: String, paragraph: String, tab: String? = null): String {
        var s = xml.replace(paragraph, "\n")
        if (tab != null) s = s.replace(tab, "\t")
        s = s.replace(Regex("<w:br[^>]*/>"), "\n").replace(Regex("<[^>]+>"), "")
        return unescape(s).replace(Regex("\n{3,}"), "\n\n").trim()
    }

    private fun unescape(s: String) = s.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&amp;", "&")
}
