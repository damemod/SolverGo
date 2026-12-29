package io.github.jackwener.dsh.service

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DshSize
import io.github.jackwener.dsh.core.feedback.Feedback
import kotlin.math.roundToInt

/**
 * Compact readable menu anchored beside the floating ball: every 48 dp row pairs a 20 dp icon
 * with its visible action label. No dimming backdrop, no focus steal; touching outside dismisses it.
 */
internal class BallMenu(context: Context, actions: List<Triple<Int, Int, () -> Unit>>, private val dismiss: () -> Unit) :
    LinearLayout(context) {

    private val dp = { v: Int -> (v * resources.displayMetrics.density).roundToInt() }
    private val rowHeight = dp(DshSize.Touch.value.toInt())
    private val padPx = dp(6)
    private val iconPx = dp(20)
    private val gapPx = dp(8)
    private val rowPadH = dp(12)
    private val labels = mutableListOf<TextView>()

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(context.getColor(R.color.overlay_mini_background))
            setStroke(dp(1), context.getColor(R.color.overlay_mini_stroke))
            cornerRadius = dp(20).toFloat()
        }
        elevation = dp(8).toFloat()
        setPadding(padPx, padPx, padPx, padPx)
        actions.forEachIndexed { index, (icon, label, action) ->
            addView(LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = GradientDrawable().apply {
                    setColor(context.getColor(R.color.overlay_mini_header))
                    cornerRadius = dp(14).toFloat()
                }
                setPadding(rowPadH, 0, rowPadH, 0)
                // The label TextView carries the accessibility text; duplicating it here makes TalkBack read twice.
                layoutParams = LayoutParams(-1, rowHeight).apply { bottomMargin = if (index == actions.lastIndex) 0 else dp(2) }
                addView(ImageView(context).apply {
                    setImageResource(icon)
                    imageTintList = ColorStateList.valueOf(context.getColor(R.color.overlay_mini_icon))
                    scaleType = ImageView.ScaleType.FIT_CENTER
                }, LinearLayout.LayoutParams(iconPx, iconPx))
                addView(TextView(context).apply {
                    text = context.getString(label)
                    textSize = 13f
                    setTextColor(context.getColor(R.color.overlay_mini_icon))
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    labels += this
                }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = gapPx })
                isClickable = true
                setOnClickListener { Feedback.haptic(this); dismiss(); action() }
            })
        }
        isClickable = true
        // Measure with the real density and font scale so the overlay window uses the true row width.
        measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
    }

    /** Keeps the menu inside narrow/safe bounds at 200% font scale or in long localizations. */
    fun constrain(maxWidthPx: Int) {
        val labelMax = (maxWidthPx - iconPx - gapPx - 2 * rowPadH - 2 * padPx).coerceAtLeast(dp(48))
        labels.forEach { it.maxWidth = labelMax }
        measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
    }

    fun onOutsideTouch(): Boolean {
        dismiss()
        return true
    }

    fun size(): Pair<Int, Int> = measuredWidth.coerceAtLeast(dp(144)) to measuredHeight.coerceAtLeast(rowHeight)

    /** Anchors beside the ball on its free side, vertically centred and clamped inside [bounds]. */
    companion object {
        fun position(
            ballX: Int, ballY: Int, ballW: Int, ballH: Int,
            menuW: Int, menuH: Int, bounds: MiniWindowGeometry.Bounds, gap: Int,
        ): Pair<Int, Int> {
            val onRight = ballX + ballW / 2 >= bounds.left + bounds.width / 2
            val x = (if (onRight) ballX - menuW - gap else ballX + ballW + gap)
                .coerceIn(bounds.left, (bounds.right - menuW).coerceAtLeast(bounds.left))
            val y = (ballY + ballH / 2 - menuH / 2)
                .coerceIn(bounds.top, (bounds.bottom - menuH).coerceAtLeast(bounds.top))
            return x to y
        }
    }
}
