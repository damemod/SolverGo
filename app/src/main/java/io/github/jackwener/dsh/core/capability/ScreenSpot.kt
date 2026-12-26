package io.github.jackwener.dsh.core.capability

/**
 * Local neighbourhood fingerprint for an actionable coordinate (absorbed from Mika's
 * `spotSignature` and dsh-Go's coordinate-reuse guard, pure JVM-testable).
 *
 * An OCR `t<n>` id names a centre obtained from one specific screenshot. Before tapping it, only
 * the neighbourhood around that centre needs to still match: a ticking status bar elsewhere on the
 * screen must not invalidate it, but a redrawn button, opened dialog or moved target must.
 */
object ScreenSpot {
    const val RADIUS = 48
    private const val GRID = 5

    fun hash(width: Int, height: Int, cx: Int, cy: Int, pixel: (Int, Int) -> Int): Long {
        var h = 1125899906842597L
        val left = (cx - RADIUS).coerceAtLeast(0)
        val top = (cy - RADIUS).coerceAtLeast(0)
        val right = (cx + RADIUS).coerceAtMost(width - 1)
        val bottom = (cy + RADIUS).coerceAtMost(height - 1)
        val spanX = (right - left).coerceAtLeast(1)
        val spanY = (bottom - top).coerceAtLeast(1)
        for (gy in 0 until GRID) {
            val y = top + spanY * gy / (GRID - 1)
            for (gx in 0 until GRID) {
                val x = left + spanX * gx / (GRID - 1)
                val c = pixel(x, y)
                val luma = ((c ushr 16) and 0xff) * 3 + ((c ushr 8) and 0xff) * 6 + (c and 0xff)
                h = 31 * h + luma
            }
        }
        return h
    }

    /** True when the target neighbourhood changed since the observation the model acted on. */
    fun changed(before: Long?, now: Long): Boolean = before != null && before != now
}
