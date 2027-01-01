package io.github.jackwener.dsh.service

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.HORIZONTAL
import android.widget.LinearLayout.VERTICAL
import android.widget.TextView
import io.github.jackwener.dsh.R
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Live small window for the agent's background screen (B01.5 v0.3): the preview fits its own aspect
 * ratio with zero letterboxing, and the only controls are a fixed top bar with exactly two 48dp
 * cells — expand and close. A short status word (and elapsed time) sits between the cells only when
 * the leftover bar width is at least a third 48dp cell, i.e. never on the smallest windows. No
 * steps, no control strip, no input affordance: tapping the preview (or the bar) opens the quick
 * panel, which owns all of that. Dragging is 1:1 past the touch slop from anywhere, and the caller
 * receives the release velocity so the service can glide the window to a corner or re-dock it. The
 * window never steals focus and has no backdrop — the user's own app stays fully interactive.
 */
internal class MiniWindowView(context: Context) : FrameLayout(context) {
    enum class Mode { Idle, Working, NeedsYou, Ended }

    private val dp = { v: Int -> (v * resources.displayMetrics.density).roundToInt() }
    private var mode = Mode.Idle
    private var hasFrame = false
    private var paused = false
    private var aspect = 0f
    private var statusWord = ""
    private var statusElapsed: String? = null
    private var buttonDown = false
    private var dragging = false
    private var downX = 0f; private var downY = 0f; private var startX = 0; private var startY = 0
    private var lastMoveX = 0f; private var lastMoveAt = 0L
    private var lastMoveY = 0f
    private var velX = 0f; private var velY = 0f
    /** The bar's fixed 48dp cells: two for the buttons, a third for the short status text. */
    private val barCell = 48

    private val content: LinearLayout
    private val frame: ImageView
    private val hint: TextView
    private val bar: LinearLayout
    private val statusText: TextView
    private val expandBtn: ImageButton
    private val closeBtn: ImageButton

    var onOpenPanel: () -> Unit = {}
    var onToggleSize: () -> Unit = {}
    var onClose: () -> Unit = {}
    var onDrag: (Int, Int) -> Unit = { _, _ -> }
    /** Absolute window origin supplied by the service; child layoutParams are not WindowManager params. */
    var windowOrigin: () -> Pair<Int, Int> = { 0 to 0 }
    var onDragStart: () -> Unit = {}
    /** Release velocity in px/s (both axes) for the service's dock / corner-snap projection. */
    var onDragEnd: (Float, Float) -> Unit = { _, _ -> }

    init {
        background = GradientDrawable().apply {
            setColor(context.getColor(R.color.overlay_mini_background))
            setStroke(dp(1), context.getColor(R.color.overlay_mini_stroke))
            cornerRadius = dp(20).toFloat()
        }
        clipToPadding = false

        frame = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(3), dp(3), dp(3), dp(3))
        }
        hint = TextView(context).apply {
            textSize = 12f
            setTextColor(context.getColor(R.color.overlay_mini_step))
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
        }
        content = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(hint, LinearLayout.LayoutParams(-1, 0, 1f))
        }
        addView(content, LayoutParams(-1, -1).apply { topMargin = dp(barCell) })

        expandBtn = iconButton(R.drawable.dsw_fullscreen_outline, R.string.ball_mini_expand) { onToggleSize() }
        closeBtn = iconButton(R.drawable.dsw_close_outline, R.string.ball_mini_close) { onClose() }
        statusText = TextView(context).apply {
            textSize = 12f
            setTextColor(context.getColor(R.color.overlay_mini_icon))
            maxLines = 1
        }
        bar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(context.getColor(R.color.overlay_mini_header))
            setPadding(dp(6), 0, dp(3), 0)
            addView(statusText, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(2) })
            addView(expandBtn, LinearLayout.LayoutParams(dp(barCell), dp(barCell)))
            addView(closeBtn, LinearLayout.LayoutParams(dp(barCell), dp(barCell)))
        }
        addView(bar, LayoutParams(-1, dp(barCell), Gravity.TOP))
        // Touch owns dragging; the node-level click action keeps TalkBack's "open panel" working.
        listOf(frame, hint, bar).forEach(::openable)
        refreshMetrics()
        val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        val touch = { v: View, e: MotionEvent ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    val (ox, oy) = windowOrigin()
                    startX = ox; startY = oy
                    lastMoveX = e.rawX; lastMoveAt = e.eventTime
                    velX = 0f; velY = 0f
                    dragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging && (abs(dx) >= slop || abs(dy) >= slop)) {
                        dragging = true
                        onDragStart()
                    }
                    if (dragging) {
                        // EMA velocity for the release projection: the last sample alone is jittery.
                        val dt = (e.eventTime - lastMoveAt).coerceAtLeast(1L)
                        velX = velX * 0.5f + (e.rawX - lastMoveX) * 1000f / dt * 0.5f
                        velY = velY * 0.5f + (e.rawY - lastMoveY) * 1000f / dt * 0.5f
                        onDrag(startX + dx.toInt(), startY + dy.toInt())
                        lastMoveX = e.rawX; lastMoveY = e.rawY; lastMoveAt = e.eventTime
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> { if (dragging) onDragEnd(velX, velY); dragging = false; true }
                MotionEvent.ACTION_UP -> {
                    if (dragging) onDragEnd(velX, velY)
                    else if (v !== bar || !onButton(e)) onOpenPanel()
                    dragging = false
                    true
                }
                else -> false
            }
        }
        // The preview, hint and the bar's text area all drag/tap; the two bar cells own their clicks.
        @SuppressLint("ClickableViewAccessibility")
        frame.setOnTouchListener(touch)
        @SuppressLint("ClickableViewAccessibility")
        hint.setOnTouchListener(touch)
        @SuppressLint("ClickableViewAccessibility")
        bar.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_DOWN) buttonDown = onButton(e)
            if (buttonDown) {
                if (e.action == MotionEvent.ACTION_UP || e.action == MotionEvent.ACTION_CANCEL) buttonDown = false
                false
            } else touch(v, e)
        }
    }

    /**
     * The touch listeners above consume touch events for dragging, so a plain click would never
     * fire; accessibility instead goes through node actions: every openable view reports a
     * labelled ACTION_CLICK that opens the panel (§2.3.6).
     */
    private fun openable(v: View) {
        v.isClickable = true
        v.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                info.addAction(AccessibilityNodeInfo.AccessibilityAction(
                    AccessibilityNodeInfo.ACTION_CLICK, context.getString(R.string.ball_mini_a11y_open_panel)))
            }

            override fun performAccessibilityAction(host: View, action: Int, args: android.os.Bundle?): Boolean {
                if (action == AccessibilityNodeInfo.ACTION_CLICK) {
                    onOpenPanel()
                    return true
                }
                return super.performAccessibilityAction(host, action, args)
            }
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
        imageTintList = ColorStateList.valueOf(context.getColor(R.color.overlay_mini_icon))
        background = GradientDrawable().apply { cornerRadius = dp(12).toFloat() }
        scaleType = ImageView.ScaleType.FIT_CENTER
        contentDescription = context.getString(label)
        setOnClickListener { click() }
    }

    /** Re-read density and font scale after a configuration change without recreating the window. */
    fun refreshMetrics() {
        (content.layoutParams as? LayoutParams)?.let { it.topMargin = dp(barCell); content.layoutParams = it }
        (background as? GradientDrawable)?.apply {
            setColor(context.getColor(R.color.overlay_mini_background))
            setStroke(dp(1), context.getColor(R.color.overlay_mini_stroke))
            cornerRadius = dp(20).toFloat()
        }
        bar.setBackgroundColor(context.getColor(R.color.overlay_mini_header))
        (bar.layoutParams as? LayoutParams)?.let { it.height = dp(barCell); bar.layoutParams = it }
        listOf(expandBtn, closeBtn).forEach { button ->
            (button.layoutParams as? LinearLayout.LayoutParams)?.let {
                it.width = dp(barCell); it.height = dp(barCell); button.layoutParams = it
            }
            button.background = GradientDrawable().apply { cornerRadius = dp(12).toFloat() }
        }
        statusText.setTextColor(context.getColor(if (mode == Mode.NeedsYou) R.color.overlay_mini_warn else R.color.overlay_mini_icon))
        hint.setTextColor(context.getColor(R.color.overlay_mini_step))
        renderContent()
    }

    /** One short state word plus the ticking elapsed time; empty hides the middle of the bar. */
    fun setStatus(word: String?, elapsed: String?) {
        statusWord = word.orEmpty().clean()
        statusElapsed = elapsed?.takeIf { it.isNotBlank() }
        renderBarStatus()
        renderA11y()
    }

    /** Hides the whole line when it can't fit; never ellipsizes, never squeezes the two cells (§2.2). */
    private fun renderBarStatus() {
        val next = listOfNotNull(statusWord.ifBlank { null }, statusElapsed)
            .joinToString(" · ").ifBlank { null }
        statusText.text = next
        val fits = next != null && MiniWindowGeometry.barStatusVisible(
            layoutParams?.width ?: measuredWidth.takeIf { it > 0 } ?: 0,
            dp(2 * barCell), dp(11), dp(barCell),
            statusText.paint.measureText(next))
        statusText.visibility = if (fits) View.VISIBLE else View.GONE
    }

    /** Window width changed (toggle/expand/refit): re-judge the bar's status line right away (§5.5). */
    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        renderBarStatus()
    }

    /** TalkBack text for the whole window: fixed title, current word, elapsed and the live/paused state. */
    private fun accessibility() = listOfNotNull(
        context.getString(R.string.ball_mini_title),
        statusWord.ifBlank { null },
        statusElapsed,
        context.getString(if (paused && hasFrame) R.string.ball_mini_paused else R.string.ball_mini_a11y_open_panel),
    ).joinToString(" · ").clean()

    private fun renderA11y() {
        val cd = accessibility()
        frame.contentDescription = cd
        hint.contentDescription = cd
        bar.contentDescription = cd
        contentDescription = cd
    }

    fun setMode(value: Mode) {
        if (mode == value) return
        mode = value
        refreshMetrics()
    }

    /** Explicit pause state: a stale feed shows 画面暂停 over the dimmed last frame, never as fake live pixels. */
    fun setPaused(value: Boolean) {
        if (paused == value) return
        paused = value
        renderContent()
    }

    private fun renderContent() {
        val ended = mode == Mode.Ended
        frame.alpha = when {
            paused && hasFrame -> 0.35f
            ended -> 0.45f
            else -> 1f
        }
        frame.visibility = if (hasFrame && mode != Mode.Idle) View.VISIBLE else View.GONE
        hint.visibility = if (frame.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        hint.text = context.getString(when {
            paused && hasFrame -> R.string.ball_mini_paused
            mode == Mode.Idle -> R.string.ball_mini_idle
            ended -> R.string.ball_mini_ended
            else -> R.string.ball_mini_ready
        })
        statusText.setTextColor(context.getColor(if (mode == Mode.NeedsYou) R.color.overlay_mini_warn else R.color.overlay_mini_icon))
        renderA11y()
    }

    fun setFrame(bitmap: android.graphics.Bitmap?) {
        paused = false // a delivered frame is a live feed again
        hasFrame = bitmap != null
        if (bitmap != null && bitmap.width > 0 && bitmap.height > 0) {
            aspect = bitmap.width.toFloat() / bitmap.height.toFloat()
        }
        frame.setImageBitmap(bitmap)
        renderContent()
    }

    /** Preview width / height, 0 before the first frame; drives the window's fitted geometry. */
    fun frameAspect(): Float = aspect

    fun setExpanded(value: Boolean) {
        expandBtn.contentDescription = context.getString(if (value) R.string.ball_mini_collapse else R.string.ball_mini_expand)
    }

    private fun String.clean() = replace("\\", "").replace('\n', ' ').replace('\r', ' ')
}
