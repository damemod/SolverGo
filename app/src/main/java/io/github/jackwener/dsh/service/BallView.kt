package io.github.jackwener.dsh.service

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.appcompat.widget.AppCompatImageView

/** Floating ball with a hold-to-stop progress ring; the ring is drawn only while a hold is armed. */
internal class BallView(context: Context) : AppCompatImageView(context) {
    var progress: Float = 0f
        set(value) { field = value.coerceIn(0f, 1f); invalidate() }

    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 3 * resources.displayMetrics.density
        color = 0xFFF59E0B.toInt()
        strokeCap = Paint.Cap.ROUND
    }
    private val arc = RectF()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (progress <= 0f) return
        val pad = paddingLeft.toFloat() + ring.strokeWidth / 2
        arc.set(pad, pad, width - pad, height - pad)
        canvas.drawArc(arc, -90f, 360f * progress, false, ring)
    }
}
