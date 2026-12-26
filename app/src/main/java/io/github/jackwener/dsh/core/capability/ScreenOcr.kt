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
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import java.util.LinkedHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One recognized line with its centre in screen pixels (tappable as `t<n>`). */
data class OcrLine(val text: String, val x: Int, val y: Int, val box: Rect? = null, val confidence: Float? = null)

/** A bounded OCR failure with an honest reason, instead of a swallowed exception. */
class OcrException(val reason: String, message: String) : IllegalStateException(message)

/**
 * On-device text recognition (ML Kit, bundled Chinese model, which also reads Latin script) for
 * screens whose accessibility tree has little text: custom-drawn UIs, Flutter, games, opaque WebViews.
 */
@Singleton
class ScreenOcr @Inject constructor() {
    private val recognizer by lazy { TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build()) }

    private val cache = object : LinkedHashMap<Long, List<OcrLine>>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, List<OcrLine>>?): Boolean = size > CACHE_SIZE
    }

    @Synchronized
    private fun cached(key: Long): List<OcrLine>? = cache[key]

    @Synchronized
    private fun remember(key: Long, lines: List<OcrLine>) { cache[key] = lines }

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
        cached(key)?.let { return it }
        val result = try {
            val image = InputImage.fromBitmap(bitmap, 0)
            withTimeout(timeoutMs) {
                suspendCancellableCoroutine<com.google.mlkit.vision.text.Text> { cont ->
                    recognizer.process(image)
                        .addOnSuccessListener { text: com.google.mlkit.vision.text.Text ->
                            if (cont.isActive) cont.resume(text)
                        }
                        .addOnFailureListener { if (cont.isActive) cont.resumeWithException(it) }
                }
            }
        } catch (e: TimeoutCancellationException) {
            throw OcrException("timeout", "Text recognition timed out after ${timeoutMs / 1000}s; the screen could not be read.")
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            throw OcrException("engine", "Text recognition failed: ${e.message ?: e.javaClass.simpleName}")
        }
        val lines = result.textBlocks.flatMap { it.lines }.mapNotNull { l ->
            val box = l.boundingBox ?: return@mapNotNull null
            val text = l.text.trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
            OcrLine(text, box.centerX(), box.centerY(), Rect(box), l.confidence.takeIf { it > 0f })
        }.sortedWith(compareBy({ it.y / ROW_PX }, { it.x }))
        remember(key, lines)
        return lines
    }

    /** A cheap content key: size plus a 32×32 sample grid, so small UI changes miss the cache. */
    fun frameKey(bitmap: Bitmap): Long {
        var h = 1125899906842597L
        h = 31 * h + bitmap.width
        h = 31 * h + bitmap.height
        for (gy in 0 until GRID) {
            val y = (bitmap.height - 1) * gy / (GRID - 1)
            for (gx in 0 until GRID) {
                val x = (bitmap.width - 1) * gx / (GRID - 1)
                h = 31 * h + bitmap.getPixel(x, y)
            }
        }
        return h
    }

    /** Local neighbourhood fingerprint around an actionable OCR line (see [ScreenSpot]). */
    fun spotKey(bitmap: Bitmap, x: Int, y: Int): Long = ScreenSpot.hash(bitmap.width, bitmap.height, x, y) { px, py ->
        bitmap.getPixel(px, py)
    }

    /**
     * D-1: black out OCR line boxes whose text matches the built-in or user redaction set before a
     * screenshot leaves the app. A password-class label without a confidently covered value, or a
     * recognition failure, returns null (omit the image) rather than leaking a secret.
     */
    suspend fun redact(bitmap: Bitmap, raw: Collection<String>): Bitmap? {
        val lines = runCatching { read(bitmap) }.getOrNull() ?: return null
        val redacted = ScreenPrivacy.redactLines(lines, raw)
        val hits = mutableListOf<OcrLine>()
        for (i in lines.indices) {
            val line = lines[i]
            val safe = redacted[i]
            if (line.box != null && safe.text != line.text) {
                hits += line
                continue
            }
            if (!SECRET_LABEL.containsMatchIn(line.text)) continue
            val value = coveredValue(lines, i)
                ?: return null // a secret label with no confidently covered value: omit the image
            hits += line
            hits += value
        }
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

    /** The value adjacent to a secret label, only when it is masked/dotted and not ordinary prose. */
    private fun coveredValue(lines: List<OcrLine>, labelIndex: Int): OcrLine? {
        val label = lines[labelIndex]
        val box = label.box ?: return null
        val masked = Regex("[•·*●\\s]+")
        val candidates = lines.filterIndexed { i, l ->
            i != labelIndex && l.box != null &&
                kotlin.math.abs(l.y - label.y) <= 80 &&
                (l.x >= box.left - 40 && l.x <= box.right + 240) &&
                (masked.matches(l.text) || ScreenPrivacy.REDACTED in l.text || "****" in l.text || l.text.all { it == '·' || it == '•' })
        }
        return candidates.minByOrNull { kotlin.math.abs(it.y - label.y) }
    }

    companion object {
        private const val GRID = 32
        private const val CACHE_SIZE = 4
        private val SECRET_LABEL = Regex("密码|口令|安全码|验证码|password|passcode|\\bpin\\b|\\bcvv\\b|\\bcvc\\b", RegexOption.IGNORE_CASE)
        /** Lines whose centres are this close vertically count as one row when sorting. */
        private const val ROW_PX = 24
        /** Bounded recognition pass; a stuck ML Kit call degrades to an honest failure. */
        const val DEFAULT_TIMEOUT_MS = 20_000L

        /** Fewer readable elements than this: the tree is not enough, recognize the screenshot too. */
        const val SPARSE = 4

        fun render(lines: List<OcrLine>): String = lines.withIndex().joinToString("") { (i, l) ->
            val low = l.confidence?.let { it < 0.5f } == true
            "[t${i + 1}] \"${l.text}\" @${l.x},${l.y}" + (if (low) " (low confidence; verify)" else "") + "\n"
        }
    }
}
