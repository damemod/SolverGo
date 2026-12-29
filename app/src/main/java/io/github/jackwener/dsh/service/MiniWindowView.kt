package io.github.jackwener.dsh.service

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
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
import android.widget.LinearLayout.VERTICAL
import android.widget.ScrollView
import android.widget.TextView
import io.github.jackwener.dsh.R
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Live small window for the agent's background display: a grip header with status and size/close
 * actions over an adaptive frame/step digest and an optional fixed control strip. Dragging from
 * anywhere detaches it from the ball; double-tapping the grip re-docks it. No focus steal and no
 * backdrop — the user's own app remains fully interactive behind it.
 */
internal class MiniWindowView(context: Context) : FrameLayout(context) {
    data class StepLine(val text: String, val done: Boolean, val current: Boolean)

    enum class Mode { Idle, Working, NeedsYou, Ended }

    private val dp = { v: Int -> (v * resources.displayMetrics.density).roundToInt() }
    private var headerHeight = dp(48)
    private var windowWidthPx = 0
    private var mode = Mode.Idle
    private var steps = emptyList<StepLine>()
    private var renderedSteps: Pair<List<StepLine>, Int>? = null
    private var hasFrame = false
    private var running = false
    private var held = false

    private val content: LinearLayout
    private val split: LinearLayout
    private val frame: ImageView
    private val stepScroll: ScrollView
    private val stepsBox: LinearLayout
    private val warnBanner: LinearLayout
    private val warnText: TextView
    private val hintText: TextView
    private val controlBar: LinearLayout
    private val holdBtn: TextView
    private val resumeBtn: TextView
    private val stopBtn: TextView
    private val inputBar: TextView
    private val stopHandler = Handler(Looper.getMainLooper())
    private var stopArmed = false
    private var stopReset: Runnable? = null
    private val stateBar: View
    private val grip: LinearLayout
    private val statusText: TextView
    private var statusHead = ""
    private val expandBtn: ImageButton
    private val closeBtn: ImageButton
    private val zoomHint: TextView
    private var expanded = false
    private var zoomed = false
    private var buttonDown = false
    private var lastHeaderTap = 0L
    private var dragging = false
    private var downX = 0f; private var downY = 0f; private var startX = 0; private var startY = 0

    var onOpenPanel: () -> Unit = {}
    var onToggleSize: () -> Unit = {}
    var onClose: () -> Unit = {}
    var onRedock: () -> Unit = {}
    var onDrag: (Int, Int) -> Unit = { _, _ -> }
    /** Absolute window origin supplied by the service; child layoutParams are not WindowManager params. */
    var windowOrigin: () -> Pair<Int, Int> = { 0 to 0 }
    var onDragStart: () -> Unit = {}
    var onDragEnd: () -> Unit = {}
    var onHold: () -> Unit = {}
    var onResume: () -> Unit = {}
    var onStop: () -> Unit = {}
    var onNeedAction: () -> Unit = {}
    /** Input affordance: hands off to the focused panel with a hold, never steals focus from the background app. */
    var onInput: () -> Unit = {}

    init {
        background = GradientDrawable().apply {
            setColor(context.getColor(R.color.overlay_mini_background))
            setStroke(dp(1), context.getColor(R.color.overlay_mini_stroke))
            cornerRadius = dp(20).toFloat()
        }
        clipToPadding = false

        stateBar = View(context).apply {
            setBackgroundColor(context.getColor(R.color.overlay_mini_done))
            layoutParams = LayoutParams(-1, dp(2), Gravity.TOP)
        }
        addView(stateBar)

        frame = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setPadding(dp(3), dp(3), dp(3), dp(3))
            contentDescription = context.getString(R.string.agent_preview_working)
        }
        stepsBox = LinearLayout(context).apply { orientation = VERTICAL }
        stepScroll = ScrollView(context).apply {
            isFocusable = false
            descendantFocusability = FOCUS_BLOCK_DESCENDANTS
            setPadding(dp(4), dp(2), dp(4), dp(2))
            addView(stepsBox, LinearLayout.LayoutParams(-1, -2))
        }
        split = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(frame, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(stepScroll, LinearLayout.LayoutParams(-1, 0, 0.55f))
        }
        warnText = TextView(context).apply {
            textSize = 11f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            setTextColor(context.getColor(R.color.overlay_mini_warn))
        }
        warnBanner = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), dp(4), dp(4), dp(4))
            setBackgroundColor(context.getColor(R.color.overlay_mini_header))
            visibility = View.GONE
            addView(warnText, LinearLayout.LayoutParams(0, -2, 1f))
            addView(textButton(R.string.ball_menu_open) { onNeedAction() }, LinearLayout.LayoutParams(-2, dp(36)))
        }
        hintText = TextView(context).apply {
            text = context.getString(R.string.ball_mini_idle)
            textSize = 12f
            setTextColor(context.getColor(R.color.overlay_mini_step))
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(8), dp(12), dp(8))
            visibility = View.GONE
        }
        holdBtn = textButton(R.string.hold_turn) { onHold() }
        resumeBtn = textButton(R.string.continue_task) { onResume() }
        stopBtn = textButton(R.string.ball_mini_stop) {
            // Stop is destructive: a second tap within 2.5 s confirms (§16.4), without a focus-stealing dialog.
            if (stopArmed) { disarmStop(); onStop() } else {
                stopArmed = true
                stopBtn.text = context.getString(R.string.ball_mini_stop_confirm)
                stopBtn.setBackgroundColor(context.getColor(R.color.overlay_mini_warn))
                stopReset = Runnable { disarmStop() }.also { stopHandler.postDelayed(it, 2500L) }
            }
        }
        controlBar = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(8), 0, dp(8), 0)
            setBackgroundColor(context.getColor(R.color.overlay_mini_header))
            visibility = View.GONE
            addView(holdBtn, buttonParams())
            addView(resumeBtn, buttonParams())
            addView(View(context).apply { layoutParams = LinearLayout.LayoutParams(0, 1, 1f) })
            addView(stopBtn, buttonParams())
            addView(textButton(R.string.ball_menu_open) { onOpenPanel() }, buttonParams())
        }
        inputBar = TextView(context).apply {
            text = context.getString(R.string.ball_mini_input_hint)
            textSize = 13f
            setTextColor(context.getColor(R.color.overlay_mini_step))
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), 0, dp(12), 0)
            background = GradientDrawable().apply {
                setColor(context.getColor(R.color.overlay_mini_header))
                cornerRadius = dp(10).toFloat()
            }
            setOnClickListener { onInput() }
            visibility = View.GONE
        }
        content = LinearLayout(context).apply {
            orientation = VERTICAL
            addView(split, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(warnBanner, LinearLayout.LayoutParams(-1, -2))
            addView(hintText, LinearLayout.LayoutParams(-1, 0, 1f))
            addView(controlBar, LinearLayout.LayoutParams(-1, dp(48)))
            addView(inputBar, LinearLayout.LayoutParams(-1, dp(48)).apply {
                topMargin = dp(4); bottomMargin = dp(8); marginStart = dp(8); marginEnd = dp(8)
            })
        }
        addView(content, LayoutParams(-1, -1).apply { topMargin = headerHeight })
        zoomHint = TextView(context).apply {
            text = context.getString(R.string.ball_mini_zoom_back)
            textSize = 11f
            setTextColor(context.getColor(R.color.overlay_mini_icon))
            gravity = Gravity.CENTER
            setPadding(dp(8), dp(6), dp(8), dp(6))
            setBackgroundColor(context.getColor(R.color.overlay_mini_header))
            visibility = View.GONE
            setOnClickListener { zoomed = false; renderContent() }
        }
        addView(zoomHint, LayoutParams(-1, -2, Gravity.BOTTOM))

        expandBtn = iconButton(R.drawable.dsw_fullscreen_outline, R.string.ball_mini_expand) { onToggleSize() }
        closeBtn = iconButton(R.drawable.dsw_close_outline, R.string.ball_mini_close) { onClose() }
        statusText = TextView(context).apply {
            text = context.getString(R.string.ball_mini_title)
            textSize = 12f
            setTextColor(context.getColor(R.color.overlay_mini_icon))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        grip = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(context.getColor(R.color.overlay_mini_header))
            setPadding(dp(6), 0, dp(3), 0)
            contentDescription = context.getString(R.string.ball_mini_title)
            addView(ImageView(context).apply {
                setImageResource(R.drawable.dsw_drag_handle_outline)
                imageTintList = ColorStateList.valueOf(context.getColor(R.color.overlay_mini_grip))
                scaleType = ImageView.ScaleType.FIT_CENTER
            }, LinearLayout.LayoutParams(dp(22), dp(22)))
            addView(statusText, LinearLayout.LayoutParams(0, -2, 1f).apply { marginStart = dp(4) })
            addView(expandBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
            addView(closeBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        addView(grip, LayoutParams(-1, headerHeight, Gravity.TOP))
        refreshMetrics()
        val slop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        val touch = { v: View, e: MotionEvent ->
            val lp = v.layoutParams
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    val (ox, oy) = windowOrigin()
                    startX = ox; startY = oy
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
                    } else if (v === frame && expanded && hasFrame) {
                        zoomed = !zoomed
                        renderContent()
                    } else if (zoomed) {
                        zoomed = false
                        renderContent()
                    } else onOpenPanel()
                    dragging = false
                    true
                }
                else -> false
            }
        }
        // The step list scrolls natively and the control strip owns its buttons; drag/tap lives on
        // the frame, idle hint and grip so a parent listener never swallows a step scroll.
        @SuppressLint("ClickableViewAccessibility")
        frame.setOnTouchListener(touch)
        @SuppressLint("ClickableViewAccessibility")
        hintText.setOnTouchListener(touch)
        @SuppressLint("ClickableViewAccessibility")
        grip.setOnTouchListener { v, e ->
            if (e.action == MotionEvent.ACTION_DOWN) buttonDown = onButton(e)
            if (buttonDown) {
                if (e.action == MotionEvent.ACTION_UP || e.action == MotionEvent.ACTION_CANCEL) buttonDown = false
                false
            } else touch(v, e)
        }
    }

    private fun buttonParams() = LinearLayout.LayoutParams(-2, dp(36)).apply { marginEnd = dp(4) }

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

    private fun textButton(label: Int, click: () -> Unit) = TextView(context).apply {
        text = context.getString(label)
        textSize = 11f
        setTextColor(context.getColor(R.color.overlay_mini_icon))
        setPadding(dp(8), dp(6), dp(8), dp(6))
        background = GradientDrawable().apply {
            setColor(context.getColor(R.color.overlay_mini_stroke))
            cornerRadius = dp(10).toFloat()
        }
        setOnClickListener { click() }
    }

    /** Re-read density and font scale after a configuration change without recreating the window. */
    fun refreshMetrics() {
        headerHeight = dp(48)
        (content.layoutParams as? LayoutParams)?.let { it.topMargin = headerHeight; content.layoutParams = it }
        (stateBar.layoutParams as? LayoutParams)?.let { it.height = dp(2); stateBar.layoutParams = it }
        (background as? GradientDrawable)?.apply {
            setColor(context.getColor(R.color.overlay_mini_background))
            setStroke(dp(1), context.getColor(R.color.overlay_mini_stroke))
            cornerRadius = dp(20).toFloat()
        }
        grip.setBackgroundColor(context.getColor(R.color.overlay_mini_header))
        (grip.layoutParams as? LayoutParams)?.let { it.height = headerHeight; grip.layoutParams = it }
        listOf(expandBtn, closeBtn).forEach { button ->
            (button.layoutParams as? LinearLayout.LayoutParams)?.let {
                it.width = dp(48); it.height = dp(48); button.layoutParams = it
            }
            button.background = GradientDrawable().apply { cornerRadius = dp(12).toFloat() }
        }
        (controlBar.layoutParams as? LinearLayout.LayoutParams)?.let { it.height = dp(48); controlBar.layoutParams = it }
        statusText.setTextColor(context.getColor(R.color.overlay_mini_icon))
        hintText.setTextColor(context.getColor(R.color.overlay_mini_step))
        renderContent()
    }

    /** Window width in px, used for the compact / medium / wide content branch. */
    fun setWindowWidth(px: Int) {
        if (windowWidthPx == px) return
        windowWidthPx = px
        renderContent()
    }

    /** One line of status: title, current state and elapsed time; sanitized against control characters. */
    fun setStatus(title: String, status: String, elapsed: String?) {
        val parts = listOfNotNull(title, status, elapsed).filter { it.isNotBlank() }
        val next = parts.joinToString(" · ").ifBlank { context.getString(R.string.ball_mini_title) }.clean()
        val head = listOfNotNull(title, status).filter { it.isNotBlank() }
            .joinToString(" · ").ifBlank { context.getString(R.string.ball_mini_title) }.clean()
        val nextWarn = status.clean()
        if (statusText.text.toString() == next && warnText.text.toString() == nextWarn) return
        // The ticking elapsed time is only a text change; full content re-layout happens on real state changes.
        val structureChanged = statusHead != head || warnText.text.toString() != nextWarn
        statusHead = head
        statusText.text = next
        contentDescription = next
        warnText.text = nextWarn
        if (structureChanged) renderContent()
    }

    /** Recent steps from the same projector as the conversation; compact width hides text lines. */
    fun setSteps(lines: List<StepLine>) {
        val bounded = lines.takeLast(MAX_STEPS)
        if (steps == bounded) return
        steps = bounded
        renderContent()
    }

    fun setMode(value: Mode) {
        if (mode == value) return
        mode = value
        renderContent()
    }

    /** Captures pause/continue availability from the same [SessionLive] as the status. */
    fun setControls(running: Boolean, held: Boolean) {
        if (this.running == running && this.held == held) return
        this.running = running
        this.held = held
        renderContent()
    }

    private fun renderContent() {
        zoomHint.visibility = if (zoomed) View.VISIBLE else View.GONE
        if (zoomed) {
            stateBar.setBackgroundColor(context.getColor(R.color.overlay_mini_stroke))
            statusText.setTextColor(context.getColor(R.color.overlay_mini_icon))
            warnBanner.visibility = View.GONE
            controlBar.visibility = View.GONE
            hintText.visibility = View.GONE
            stepScroll.visibility = View.GONE
            frame.alpha = 1f
            frame.visibility = if (hasFrame) View.VISIBLE else View.GONE
            split.orientation = VERTICAL
            (frame.layoutParams as? LinearLayout.LayoutParams)?.let {
                it.width = -1; it.height = 0; it.weight = 1f; frame.layoutParams = it
            }
            split.visibility = if (hasFrame) View.VISIBLE else View.GONE
            return
        }
        val w = if (windowWidthPx > 0) windowWidthPx else width
        val compact = w < dp(200)
        val wide = w >= dp(280)
        stateBar.setBackgroundColor(context.getColor(when (mode) {
            Mode.NeedsYou -> R.color.overlay_mini_warn
            Mode.Ended -> R.color.overlay_mini_done
            Mode.Working -> R.color.overlay_mini_working
            else -> R.color.overlay_mini_stroke
        }))
        statusText.setTextColor(context.getColor(if (mode == Mode.NeedsYou) R.color.overlay_mini_warn else R.color.overlay_mini_icon))
        warnBanner.visibility = if (mode == Mode.NeedsYou) View.VISIBLE else View.GONE
        controlBar.visibility = if (!compact && mode != Mode.Idle && mode != Mode.Ended) View.VISIBLE else View.GONE
        // Direct inline IME inside a FLAG_NOT_FOCUSABLE overlay is unverified on device; tap-to-panel is
        // the deterministic path and keeps §7.5 "input holds the run" without focus stealing.
        inputBar.visibility = if (!compact) View.VISIBLE else View.GONE
        if (controlBar.visibility != View.VISIBLE) disarmStop()
        holdBtn.visibility = if (running && !held) View.VISIBLE else View.GONE
        resumeBtn.visibility = if (held) View.VISIBLE else View.GONE
        stopBtn.visibility = if (running || held) View.VISIBLE else View.GONE
        // Tapping the frame already opens the quick panel; drop that duplicate action before
        // the window is wide enough to fit four 48dp buttons.
        controlBar.getChildAt(4).visibility = if (wide) View.VISIBLE else View.GONE
        when (mode) {
            Mode.Idle -> {
                split.visibility = View.GONE
                hintText.visibility = View.VISIBLE
                hintText.text = context.getString(R.string.ball_mini_idle)
            }
            Mode.Ended -> {
                frame.alpha = 0.45f
                frame.visibility = if (hasFrame) View.VISIBLE else View.GONE
                split.orientation = VERTICAL
                (frame.layoutParams as? LinearLayout.LayoutParams)?.let { it.width = -1; it.height = 0; it.weight = 1f; frame.layoutParams = it }
                stepScroll.visibility = View.GONE
                split.visibility = if (hasFrame) View.VISIBLE else View.GONE
                hintText.visibility = if (hasFrame) View.GONE else View.VISIBLE
                hintText.text = context.getString(R.string.ball_mini_ended)
            }
            Mode.Working, Mode.NeedsYou -> {
                frame.alpha = 1f
                frame.visibility = if (hasFrame) View.VISIBLE else View.GONE
                val maxSteps = if (compact) 0 else if (wide) MAX_STEPS else 3
                val showSteps = mode == Mode.Working && maxSteps > 0 && steps.isNotEmpty()
                stepScroll.visibility = if (showSteps) View.VISIBLE else View.GONE
                split.orientation = if (wide) HORIZONTAL else VERTICAL
                if (wide) {
                    (frame.layoutParams as? LinearLayout.LayoutParams)?.let {
                        it.width = 0; it.weight = 40f; it.height = -1; frame.layoutParams = it
                    }
                    (stepScroll.layoutParams as? LinearLayout.LayoutParams)?.let {
                        it.width = 0; it.weight = 60f; it.height = -1; stepScroll.layoutParams = it
                    }
                } else {
                    (frame.layoutParams as? LinearLayout.LayoutParams)?.let {
                        it.width = -1; it.height = 0; it.weight = if (showSteps) 45f else 1f; frame.layoutParams = it
                    }
                    (stepScroll.layoutParams as? LinearLayout.LayoutParams)?.let {
                        it.width = -1; it.height = 0; it.weight = 55f; stepScroll.layoutParams = it
                    }
                }
                split.visibility = if (hasFrame || showSteps) View.VISIBLE else View.GONE
                hintText.visibility = if (hasFrame || showSteps || mode == Mode.NeedsYou) View.GONE else View.VISIBLE
                hintText.text = context.getString(if (mode == Mode.Working) R.string.ball_mini_ready else R.string.ball_mini_idle)
                if (showSteps) renderSteps(maxSteps)
            }
        }
    }

    private fun renderSteps(maxSteps: Int) {
        val visible = steps.takeLast(maxSteps)
        if (renderedSteps?.first === steps && renderedSteps?.second == maxSteps) return
        renderedSteps = steps to maxSteps
        stepsBox.removeAllViews()
        visible.forEach { step ->
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.TOP
                setPadding(0, dp(2), 0, dp(2))
            }
            row.addView(TextView(context).apply {
                text = if (step.done) "✓" else "•"
                textSize = 12f
                setTextColor(context.getColor(if (step.current) R.color.overlay_mini_icon else R.color.overlay_mini_step))
                setPadding(0, 0, dp(6), 0)
            }, LinearLayout.LayoutParams(-2, -2))
            row.addView(TextView(context).apply {
                text = step.text.clean()
                textSize = 11f
                maxLines = 2
                ellipsize = android.text.TextUtils.TruncateAt.END
                setTextColor(context.getColor(if (step.current) R.color.overlay_mini_icon else R.color.overlay_mini_step))
                typeface = if (step.current) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
            }, LinearLayout.LayoutParams(0, -2, 1f))
            stepsBox.addView(row, LinearLayout.LayoutParams(-1, -2))
        }
    }

    fun setFrame(bytes: ByteArray?) {
        setFrame(if (bytes == null) null else android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size))
    }

    /** Main-thread view update; the caller decodes JPEG bytes off-thread. */
    fun setFrame(bitmap: android.graphics.Bitmap?) {
        val changed = hasFrame != (bitmap != null)
        hasFrame = bitmap != null
        frame.setImageBitmap(bitmap)
        // Do not recycle the previous bitmap immediately: RenderNode may still reference it.
        if (changed) renderContent()
    }

    fun setExpanded(value: Boolean) {
        expanded = value
        zoomed = false
        expandBtn.contentDescription = context.getString(if (value) R.string.ball_mini_collapse else R.string.ball_mini_expand)
    }

    fun isExpanded(): Boolean = expanded

    private fun String.clean() = replace("\\", "").replace('\n', ' ').replace('\r', ' ')

    internal fun branchForTest(): String {
        val w = if (windowWidthPx > 0) windowWidthPx else width
        return if (w < dp(200)) "compact" else if (w >= dp(280)) "wide" else "medium"
    }

    private fun disarmStop() {
        stopReset?.let { stopHandler.removeCallbacks(it) }
        stopReset = null
        stopArmed = false
        stopBtn.text = context.getString(R.string.ball_mini_stop)
        stopBtn.setBackgroundColor(context.getColor(R.color.overlay_mini_header))
    }

    companion object {
        const val MAX_STEPS = 5
    }
}
