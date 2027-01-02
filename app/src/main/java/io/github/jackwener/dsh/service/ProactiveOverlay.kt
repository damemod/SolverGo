package io.github.jackwener.dsh.service

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DshSize
import io.github.jackwener.dsh.core.feedback.Feedback
import kotlin.math.roundToInt

/**
 * B07 只读主动引导, the two overlay surfaces the accessibility service draws:
 * - [ProactiveChip]: the one suggestion chip at the top of the screen (say + 指给我看/忽略/不再提示);
 * - [ProactiveHighlight]: a click-through frame around the suggested node with a DSH 建议 badge.
 * Both are TYPE_ACCESSIBILITY_OVERLAY windows owned by DshAccessibilityService (no new permission);
 * the highlight never takes touches, so the user taps the real app button themselves.
 */
internal class ProactiveChip(
    context: Context,
    say: String,
    actions: List<Pair<Int, () -> Unit>>,
) : LinearLayout(context) {

    private val dp = { v: Int -> (v * resources.displayMetrics.density).roundToInt() }

    init {
        orientation = VERTICAL
        background = GradientDrawable().apply {
            setColor(context.getColor(R.color.overlay_mini_background))
            setStroke(dp(1), context.getColor(R.color.overlay_mini_stroke))
            cornerRadius = dp(16).toFloat()
        }
        elevation = dp(6).toFloat()
        setPadding(dp(12), dp(8), dp(12), dp(4))
        addView(TextView(context).apply {
            text = context.getString(R.string.proactive_badge)
            textSize = 11f
            setTextColor(context.getColor(R.color.overlay_mini_icon))
            alpha = 0.8f
        })
        addView(TextView(context).apply {
            text = say
            textSize = 14f
            setTextColor(context.getColor(R.color.overlay_mini_icon))
            maxLines = 3
            ellipsize = TextUtils.TruncateAt.END
        }, LayoutParams(-2, -2).apply { topMargin = dp(4) })
        val row = LinearLayout(context).apply { orientation = HORIZONTAL }
        actions.forEachIndexed { i, (label, action) ->
            row.addView(TextView(context).apply {
                text = context.getString(label)
                textSize = 13f
                setTextColor(context.getColor(R.color.overlay_mini_icon))
                background = GradientDrawable().apply {
                    setColor(context.getColor(R.color.overlay_mini_header))
                    cornerRadius = dp(10).toFloat()
                }
                gravity = Gravity.CENTER
                setPadding(dp(10), 0, dp(10), 0)
                isClickable = true
                contentDescription = context.getString(label)
                setOnClickListener { Feedback.haptic(this); action() }
            }, LayoutParams(-2, dp(DshSize.Touch.value.toInt())).apply {
                marginEnd = if (i == actions.lastIndex) 0 else dp(8)
                topMargin = dp(6)
            })
        }
        addView(row)
        measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
    }

    /** Keeps long suggestions inside narrow/safe bounds at large font scales. */
    fun constrain(maxWidthPx: Int) {
        val max = (maxWidthPx - 2 * dp(12)).coerceAtLeast(dp(160))
        (getChildAt(1) as TextView).maxWidth = max
        measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
    }

    fun size(): Pair<Int, Int> = measuredWidth to measuredHeight
}

/** The click-through frame + badge; the overlay window itself is sized to the node's bounds. */
internal class ProactiveHighlight(context: Context) : FrameLayout(context) {

    private val dp = { v: Int -> (v * resources.displayMetrics.density).roundToInt() }

    init {
        addView(View(context).apply {
            background = GradientDrawable().apply {
                setStroke(dp(3), context.getColor(R.color.overlay_mini_stroke))
                cornerRadius = dp(8).toFloat()
            }
        })
        // The badge hangs at the frame's bottom edge; a small negative margin keeps it inside.
        addView(TextView(context).apply {
            text = context.getString(R.string.proactive_badge)
            textSize = 11f
            setTextColor(context.getColor(R.color.overlay_mini_icon))
            background = GradientDrawable().apply {
                setColor(context.getColor(R.color.overlay_mini_background))
                setStroke(dp(1), context.getColor(R.color.overlay_mini_stroke))
                cornerRadius = dp(6).toFloat()
            }
            setPadding(dp(6), dp(2), dp(6), dp(2))
        }, LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply { bottomMargin = dp(4); marginStart = dp(4) })
    }
}
