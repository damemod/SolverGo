package io.github.jackwener.dsh.core.capability

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One recognized line with its centre in screen pixels (tappable as `t<n>`). */
data class OcrLine(val text: String, val x: Int, val y: Int, val box: Rect? = null)

/**
 * On-device text recognition (ML Kit, bundled Chinese model, which also reads Latin script) for
 * screens whose accessibility tree has little text: custom-drawn UIs, Flutter, games, opaque WebViews.
 */
@Singleton
class ScreenOcr @Inject constructor() {
    private val recognizer by lazy { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }

    private data class Cached(val key: Long, val lines: List<OcrLine>)
    @Volatile private var cache: Cached? = null

    /**
     * Lines top to bottom, then left to right. [bitmap] is in screen pixels.
     *
     * Recognition is the slow last-resort path (custom-drawn screens only). Identical frames reuse
     * the previous result — repeated reads after a no-op action no longer pay the full ML Kit pass
     * again — and a recognition that hangs is bounded by [timeoutMs] so a read cannot stall for
     * minutes.
     */
    suspend fun read(bitmap: Bitmap, timeoutMs: Long = DEFAULT_TIMEOUT_MS): List<OcrLine> {
        val key = frameKey(bitmap)
        cache?.takeIf { it.key == key }?.let { return it.lines }
        val image = InputImage.fromBitmap(bitmap, 0)
        val result = withTimeout(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                recognizer.process(image)
                    .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
                    .addOnFailureListener { if (cont.isActive) cont.resumeWithException(it) }
            }
        }
        val lines = result.textBlocks.flatMap { it.lines }.mapNotNull { l ->
            val box = l.boundingBox ?: return@mapNotNull null
            l.text.trim().takeIf { it.isNotEmpty() }?.let { OcrLine(it, box.centerX(), box.centerY(), Rect(box)) }
        }.sortedWith(compareBy({ it.y / ROW_PX }, { it.x }))
        cache = Cached(key, lines)
        return lines
    }

    /** A cheap content key: size plus a 16×16 sample grid, so a changed screen always misses the cache. */
    private fun frameKey(bitmap: Bitmap): Long {
        var h = 1125899906842597L
        h = 31 * h + bitmap.width
        h = 31 * h + bitmap.height
        for (gy in 0 until 16) {
            val y = (bitmap.height - 1) * gy / 15
            for (gx in 0 until 16) {
                val x = (bitmap.width - 1) * gx / 15
                h = 31 * h + bitmap.getPixel(x, y)
            }
        }
        return h
    }

    /**
     * D-1: black out OCR line boxes whose text matches the user's redaction set before a screenshot
     * leaves the app. Non-matching lines stay untouched; if OCR fails the original bitmap is returned
     * only when no redaction was asked for, otherwise null (fail closed for a privacy policy).
     */
    suspend fun redact(bitmap: Bitmap, raw: Collection<String>): Bitmap? {
        val regexes = ScreenPrivacy.compile(raw)
        if (regexes.isEmpty()) return bitmap
        val lines = runCatching { read(bitmap) }.getOrNull() ?: return null
        val hits = lines.filter { line -> line.box != null && ScreenPrivacy.redact(line.text, regexes) != line.text }
        if (hits.isEmpty()) return bitmap
        val out = bitmap.copy(Bitmap.Config.ARGB_8888, true) ?: return null
        val canvas = Canvas(out)
        val paint = Paint().apply { color = Color.BLACK; style = Paint.Style.FILL }
        for (line in hits) {
            val b = line.box ?: continue
            canvas.drawRect(b.left.toFloat() - 2f, b.top.toFloat() - 2f, b.right.toFloat() + 2f, b.bottom.toFloat() + 2f, paint)
        }
        return out
    }

    companion object {
        /** Lines whose centres are this close vertically count as one row when sorting. */
        private const val ROW_PX = 24
        /** Bounded recognition pass; a stuck ML Kit call degrades to an honest failure. */
        const val DEFAULT_TIMEOUT_MS = 20_000L

        /** Fewer readable elements than this: the tree is not enough, recognize the screenshot too. */
        const val SPARSE = 4

        fun render(lines: List<OcrLine>): String = lines.withIndex().joinToString("") { (i, l) -> "[t${i + 1}] \"${l.text}\" @${l.x},${l.y}\n" }
    }
}
