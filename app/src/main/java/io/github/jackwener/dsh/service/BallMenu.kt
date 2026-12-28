package io.github.jackwener.dsh.service

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import io.github.jackwener.dsh.core.feedback.Feedback
import kotlin.math.roundToInt

/**
 * Compact icon-only fan menu anchored beside the floating ball. No text, no dimming backdrop, no
 * focus steal: one tap per action, and touching outside dismisses it. TalkBack reads the labels.
 */
internal class BallMenu(context: Context, actions: List<Triple<Int, Int, () -> Unit>>, private val dismiss: () -> Unit) :
    LinearLayout(context) {

    private val dp = { v: Int -> (v * resources.displayMetrics.density).roundToInt() }
    private val rowSize = dp(40)
    private val padPx = dp(6)

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(0xF20F1115.toInt())
            setStroke(dp(1), 0x33FFFFFF.toInt())
            cornerRadius = dp(20).toFloat()
        }
        elevation = dp(8).toFloat()
        setPadding(padPx, padPx, padPx, padPx)
        actions.forEachIndexed { index, (icon, label, action) ->
            addView(ImageButton(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(Color.WHITE)
                scaleType = ImageView.ScaleType.FIT_CENTER
                background = GradientDrawable().apply {
                    setColor(0x1AFFFFFF.toInt())
                    cornerRadius = (rowSize / 2).toFloat()
                }
                contentDescription = context.getString(label)
                layoutParams = LayoutParams(rowSize, rowSize).apply { bottomMargin = if (index == actions.lastIndex) 0 else dp(2) }
                setOnClickListener { Feedback.haptic(this); dismiss(); action() }
            })
        }
        isClickable = true
    }

    fun onOutsideTouch(): Boolean {
        dismiss()
        return true
    }

    fun size(): Pair<Int, Int> = (rowSize + padPx * 2) to (padPx * 2 + childCount * (rowSize + dp(2)) - dp(2))

    /** Anchors beside the ball on its free side, vertically centred and clamped on screen. */
    companion object {
        fun position(ballX: Int, ballY: Int, ballW: Int, ballH: Int, menuW: Int, menuH: Int, screenW: Int, screenH: Int, gap: Int): Pair<Int, Int> {
            val onRight = ballX + ballW / 2 >= screenW / 2
            val x = (if (onRight) ballX - menuW - gap else ballX + ballW + gap).coerceIn(0, (screenW - menuW).coerceAtLeast(0))
            val y = (ballY + ballH / 2 - menuH / 2).coerceIn(0, (screenH - menuH).coerceAtLeast(0))
            return x to y
        }
    }
}
