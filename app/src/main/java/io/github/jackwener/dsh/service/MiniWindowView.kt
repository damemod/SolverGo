package io.github.jackwener.dsh.service

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.HORIZONTAL
import android.widget.TextView
import io.github.jackwener.dsh.R
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Live small window for the agent's background display: a grip header (expand, close) over the frame.
 * Dragging from anywhere detaches it from the ball; double-tapping the grip re-docks it.
 * No focus steal and no backdrop — the user's own app remains fully interactive behind it.
 */
internal class MiniWindowView(context: Context) : FrameLayout(context) {
    private val dp = { v: Int -> (v * resources.displayMetrics.density).roundToInt() }
    private val headerHeight = dp(28)
    private val frame: ImageView
    private val grip: LinearLayout
    private val expandBtn: ImageButton
    private val closeBtn: ImageButton
    private var expanded = false
    private var lastHeaderTap = 0L
    private var dragging = false
    private var downX = 0f; private var downY = 0f; private var startX = 0; private var startY = 0

    var onOpenPanel: () -> Unit = {}
    var onToggleSize: () -> Unit = {}
    var onClose: () -> Unit = {}
    var onRedock: () -> Unit = {}
    var onDrag: (Int, Int) -> Unit = { _, _ -> }
    var onDragStart: () -> Unit = {}
    var onDragEnd: () -> Unit = {}

    init {
        background = GradientDrawable().apply {
            setColor(0xE60F1115.toInt())
            setStroke(dp(1), 0x33FFFFFF.toInt())
            cornerRadius = dp(12).toFloat()
        }
        clipToPadding = false
        frame = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(3), headerHeight + dp(3), dp(3), dp(3))
            contentDescription = context.getString(R.string.agent_preview_working)
        }
        addView(frame, LayoutParams(-1, -1))

        expandBtn = iconButton(R.drawable.dsw_fullscreen_outline, R.string.ball_mini_expand) { onToggleSize() }
        closeBtn = iconButton(R.drawable.dsw_close_outline, R.string.ball_mini_close) { onClose() }
        grip = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(0xCC1A1D24.toInt())
            setPadding(dp(6), 0, dp(3), 0)
            contentDescription = context.getString(R.string.ball_mini_title)
            addView(ImageView(context).apply {
                setImageResource(R.drawable.dsw_drag_handle_outline)
                imageTintList = ColorStateList.valueOf(0x99FFFFFF.toInt())
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(dp(22), dp(22)))
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(0, 0, 1f) })
            addView(expandBtn, LinearLayout.LayoutParams(dp(28), dp(26)))
            addView(closeBtn, LinearLayout.LayoutParams(dp(28), dp(26)))
        }
        addView(grip, LayoutParams(-1, headerHeight, Gravity.TOP))
        val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        val touch = { v: View, e: MotionEvent ->
            val lp = v.layoutParams
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    if (lp is WindowManager.LayoutParams) { startX = lp.x; startY = lp.y }
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && (abs(dx) >= slop || abs(dy) >= slop)) {
                        dragging = true
                        onDragStart()
                    }
                    if (dragging) onDrag(startX + dx.toInt(), startY + dy.toInt())
                    true
                }
                MotionEvent.ACTION_CANCEL -> { if (dragging) onDragEnd(); dragging = false; true }
                MotionEvent.ACTION_UP -> {
                    if (dragging) onDragEnd()
                    else if (v === grip) {
                        val now = e.eventTime
                        if (now - lastHeaderTap < ViewConfiguration.getDoubleTapTimeout().toLong()) {
                            lastHeaderTap = 0L
                            onRedock()
                        } else lastHeaderTap = now
                    } else onOpenPanel()
                    dragging = false
                    true
                }
                else -> false
            }
        }
        @SuppressLint("ClickableViewAccessibility")
        frame.setOnTouchListener(touch)
        @SuppressLint("ClickableViewAccessibility")
        grip.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_DOWN && onButton(e)) false
            else touch(v, e)
        }
    }

    private fun onButton(e: MotionEvent): Boolean {
        val pos = IntArray(2)
        return listOf(expandBtn, closeBtn).any { b ->
            b.getLocationOnScreen(pos)
            e.rawX >= pos[0] && e.rawX <= pos[0] + b.width && e.rawY >= pos[1] && e.rawY <= pos[1] + b.height
        }
    }

    private fun iconButton(icon: Int, label: Int, click: () -> Unit) = ImageButton(context).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(0xE6FFFFFF.toInt())
        background = GradientDrawable().apply { cornerRadius = dp(8).toFloat() }
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = context.getString(label)
        setOnClickListener { click() }
    }

    fun setFrame(bytes: ByteArray?) {
        if (bytes == null) frame.setImageDrawable(null)
        else frame.setImageBitmap(android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    }

    fun setExpanded(value: Boolean) {
        expanded = value
        expandBtn.contentDescription = context.getString(if (value) R.string.ball_mini_collapse else R.string.ball_mini_expand)
    }

    fun isExpanded(): Boolean = expanded
}
