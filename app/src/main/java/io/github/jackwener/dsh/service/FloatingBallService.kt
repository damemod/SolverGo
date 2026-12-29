package io.github.jackwener.dsh.service

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BlurMaskFilter
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.hardware.input.InputManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.HapticFeedbackConstants
import android.view.RoundedCorner
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.MainActivity
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.AgentScreen
import io.github.jackwener.dsh.core.capability.CapabilityHub
import io.github.jackwener.dsh.core.capability.LiveCall
import io.github.jackwener.dsh.core.data.BallSize
import io.github.jackwener.dsh.core.data.BallOpacity
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.feedback.Feedback
import io.github.jackwener.dsh.core.platform.ActivityStarts
import io.github.jackwener.dsh.core.platform.Notifications
import io.github.jackwener.dsh.core.session.Block
import io.github.jackwener.dsh.core.session.RowStatus
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.feature.conversation.ToolPresentation
import io.github.jackwener.dsh.feature.quick.QuickActivity
import io.github.jackwener.dsh.feature.quick.ScreenContext
import io.github.jackwener.dsh.feature.quick.QuickScreenCapture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.Job
import javax.inject.Inject
import kotlin.math.abs

/**
 * Edge-docked floating button that opens the quick panel from any app. Hidden while our own UI is in front.
 * Pulses while a turn runs and turns orange when a conversation waits for the user; a tap then opens that
 * conversation (TapTargets), otherwise the quick panel;
 * a double tap sends the current screen to the quick panel; a hold stops a running task with a visible ring,
 * and a horizontal fling moves the ball to the opposite edge.
 *
 * With 操作时显示状态 on, a one-line capsule beside it says what the running turn does (or that it
 * needs the user, or how it ended), and a glowing border frames the screen while the agent
 * operates the user's own screen. None of them shows in DSH's own screenshots ([withoutOverlays]).
 */
@AndroidEntryPoint
class FloatingBallService : Service() {
    @Inject lateinit var store: SessionStore
    @Inject lateinit var settings: SettingsRepository
    @Inject lateinit var hub: CapabilityHub
    @Inject lateinit var agentScreen: AgentScreen
    @Inject lateinit var quickCapture: QuickScreenCapture
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var wm: WindowManager
    private var view: BallView? = null
    private var ballSize = BallSize.Medium
    private var idleOpacity = BallOpacity.Medium.alpha
    private lateinit var geo: BallGeometry
    private var pulse: ObjectAnimator? = null
    private var capsule: TextView? = null
    /** Live miniature of the agent's background screen, shown beside the ball only while a display exists. */
    private var mini: MiniWindowView? = null
    private var activeDisplayId: Int? = null
    private var miniJob: Job? = null
    private var miniStamp = 0
    /** The small window can be expanded and dragged independently; double-tapping its grip re-docks it. */
    private var miniExpanded = false
    private var miniDetached = false
    private var miniFraction = 0.5f
    private var miniFrameWidth = 240
    private var miniOn = true
    private var miniClosed = false
    private var miniStill = 0
    /** Single-tap fan menu; never shown while the ball is being dragged or our own UI is in front. */
    private var menu: BallMenu? = null
    private var menuOpen = false
    /** The conversation the capsule speaks for (tap opens it). */
    private var capsuleSession: String? = null
    private var border: ControlBorder? = null
    private var borderPulse: ObjectAnimator? = null
    private var inFront = false
    private var dragging = false
    private var statusOn = true
    private var controlling = false
    private var running = false
    private val gesture = BallGesture()
    private var holdJob: Job? = null
    /** Captures in progress that asked for the overlays to be hidden, and when the first hid them (0: nothing was shown). */
    private var shotHides = 0
    private var hiddenAt = 0L
    private var destroyed = false
    private var singleTapCb: Runnable? = null
    private var longPressCb: Runnable? = null
    private val appInFront = object : DefaultLifecycleObserver {
        override fun onStart(owner: LifecycleOwner) { inFront = true; render() }
        override fun onStop(owner: LifecycleOwner) { inFront = false; render() }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate() {
        super.onCreate()
        val fgsOk = runCatching {
            startForeground(Notifications.ID_BALL, NotificationCompat.Builder(this, Notifications.CHANNEL_MONITOR)
                .setSmallIcon(R.drawable.ic_stat_dsh).setContentTitle(getString(R.string.ball_running)).setOngoing(true).setSilent(true)
                .setContentIntent(Notifications.openRunning(this)).build(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        }.isSuccess
        if (!fgsOk || !Settings.canDrawOverlays(this)) { stopSelf(); return }
        wm = getSystemService(WindowManager::class.java)
        // The ball comes up at its chosen size (a read of the already-loaded settings), not resized a frame later.
        scope.launch {
            ballSize = settings.current().ballSize
            if (!destroyed) addBall()
        }
        scope.launch { settings.settings.map { it.ballMini }.distinctUntilChanged().collect { miniOn = it; render() } }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun addBall() {
        geo = BallGeometry(ballSize, resources.displayMetrics.density)
        val (screenW, screenH) = screenSize(wm)
        val lp = WindowManager.LayoutParams(geo.window, geo.window, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenW - geo.window - geo.margin; y = screenH / 3
        }
        val v = BallView(this).apply {
            setImageResource(R.drawable.ic_ball)
            setPadding(geo.inset, geo.inset, geo.inset, geo.inset)
            alpha = idleOpacity
            contentDescription = getString(R.string.app_name)
        }
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var lastTap = 0L
        val singleTap = Runnable { if (!destroyed) toggleMenu() }.also { singleTapCb = it }
        val doubleTapMs = ViewConfiguration.getDoubleTapTimeout().toLong()
        var lastMoveX = 0f; var lastMoveAt = 0L; var velocityX = 0f
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    v.removeCallbacks(singleTap)
                    downX = e.rawX; downY = e.rawY; startX = lp.x; startY = lp.y
                    lastMoveX = e.rawX; lastMoveAt = e.eventTime; velocityX = 0f
                    gesture.down(SystemClock.uptimeMillis(), canStop = running)
                    scheduleHold(v)
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    lp.x = startX + (e.rawX - downX).toInt(); lp.y = startY + (e.rawY - downY).toInt()
                    runCatching { wm.updateViewLayout(v, lp) }
                    placeMini()
                    val dt = (e.eventTime - lastMoveAt).coerceAtLeast(1L)
                    velocityX = (e.rawX - lastMoveX) * 1000f / dt
                    lastMoveX = e.rawX; lastMoveAt = e.eventTime
                    if (!dragging && (abs(e.rawX - downX) >= BallGesture.SLOP_PX || abs(e.rawY - downY) >= BallGesture.SLOP_PX)) {
                        v.removeCallbacks(singleTap); lastTap = 0L
                        dragging = true; holdJob?.cancel(); gesture.moved(); v.progress = 0f; render()
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.removeCallbacks(singleTap); lastTap = 0L
                    holdJob?.cancel(); gesture.cancel(); v.progress = 0f; dragging = false; placeCapsule(); render(); true
                }
                MotionEvent.ACTION_UP -> {
                    holdJob?.cancel()
                    val canStop = running
                    val release = gesture.up(SystemClock.uptimeMillis(), canStop)
                    v.progress = 0f
                    dragging = false
                    when (release) {
                        BallGesture.Release.Stop, BallGesture.Release.Stopped -> Unit
                        BallGesture.Release.Voice -> openVoice()
                        BallGesture.Release.Cancelled -> Unit
                        BallGesture.Release.Tap -> {
                            Feedback.haptic(v)
                            // A single tap waits out the double-tap window; a second tap inside it sends the screen.
                            if (e.eventTime - lastTap < doubleTapMs) { v.removeCallbacks(singleTap); lastTap = 0; sendScreen() }
                            else { lastTap = e.eventTime; v.postDelayed(singleTap, doubleTapMs) }
                        }
                        else -> {
                            v.removeCallbacks(singleTap); lastTap = 0L
                            // Re-read the screen on every drop; a deliberate fling crosses to the other edge.
                            val w = screenSize(wm).first
                            val onRight = BallGesture.flingSide(lp.x, geo.window, w, velocityX) ?: (lp.x + geo.window / 2 >= w / 2)
                            lp.x = geo.snapX(if (onRight) w else 0, w)
                            runCatching { wm.updateViewLayout(v, lp) }
                        }
                    }
                    placeCapsule(); placeMini(); placeMenu(); render()
                    true
                }
                else -> false
            }
        }
        if (runCatching { wm.addView(v, lp) }.isFailure) { stopSelf(); return }
        view = v
        addCapsule()
        active = this
        ProcessLifecycleOwner.get().lifecycle.addObserver(appInFront)
        scope.launch {
            store.status.map { st -> st.entries.firstOrNull { it.value == RowStatus.Approval || it.value == RowStatus.Question }?.key to st.values.any { it == RowStatus.Running } }
                .distinctUntilChanged().collect { (waiting, isRunning) -> running = isRunning; show(waiting, isRunning) }
        }
        scope.launch { settings.settings.map { it.ballStatus }.distinctUntilChanged().collect { statusOn = it; render() } }
        scope.launch { settings.settings.map { it.ballSize }.distinctUntilChanged().collect { if (it != ballSize) { ballSize = it; applySize() } } }
        scope.launch { settings.settings.map { it.ballOpacity }.distinctUntilChanged().collect { idleOpacity = it.alpha; render() } }
        scope.launch { agentScreen.displays.collect { map -> followMini(map.keys.firstOrNull()?.let { map[it] }) } }
        scope.launch { followStatus() }
        scope.launch { followControl() }
    }

    /** Advances the ring; stopping on completion records a StopSummary and holds the turn state. */
    private fun scheduleHold(v: BallView) {
        holdJob?.cancel()
        holdJob = scope.launch {
            while (true) {
                val at = gesture.nextAt() ?: break
                // Interpolate the 700 ms fill so the progress ring animates continuously, not in two jumps.
                val step = if (gesture.state == BallGesture.State.Filling) 32L
                    else (at - SystemClock.uptimeMillis()).coerceAtLeast(0L)
                delay(step)
                if (gesture.tick(SystemClock.uptimeMillis())) {
                    v.progress = 1f
                    Feedback.haptic(v, HapticFeedbackConstants.LONG_PRESS)
                    scope.launch { capsuleSession?.let { store.stop(it) } ?: store.stop() }
                    break
                }
                v.progress = gesture.progress(SystemClock.uptimeMillis())
            }
        }
    }

    /** Ball, capsule and border visibility from the current state; the only place that changes it. */
    private fun render() {
        if (destroyed) return
        val shooting = shotHides > 0
        view?.visibility = when { inFront -> View.GONE; shooting -> View.INVISIBLE; else -> View.VISIBLE }
        view?.alpha = if (capsuleSession != null || running || dragging) 1f else idleOpacity
        val showMini = miniOn && !miniClosed && !inFront && !shooting && activeDisplayId != null
        mini?.visibility = if (showMini) View.VISIBLE else View.GONE
        placeMini()
        capsule?.visibility = if (statusOn && !inFront && !shooting && !dragging && capsuleSession != null) View.VISIBLE else View.GONE
        placeCapsule()
        if (!showMini || !statusOn || dragging || inFront || shooting) closeMenu()
        val showBorder = statusOn && controlling && !shooting && (border != null || addBorder())
        border?.visibility = if (showBorder) View.VISIBLE else View.GONE
        if (showBorder && borderPulse == null) borderPulse = ObjectAnimator.ofFloat(border, View.ALPHA, 1f, 0.45f).apply {
            duration = 1200; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; start()
        } else if (!showBorder) { borderPulse?.cancel(); borderPulse = null }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    /** One overlay window showing the background screen's live frame, with a grip header for size and close. */
    private fun addMini() {
        val m = MiniWindowView(this).apply {
            visibility = View.GONE
            onOpenPanel = { open() }
            onToggleSize = { toggleMini() }
            onClose = { miniClosed = true; render() }
            onRedock = { miniDetached = false; placeMini() }
            // A dragged window snaps back beside the ball on release, so it keeps following it.
            onDragStart = { miniDetached = true }
            onDragEnd = { miniDetached = false; placeMini() }
            onDrag = { x, y ->
                val (sw, sh) = screenSize(wm)
                (layoutParams as? WindowManager.LayoutParams)?.let { mlp ->
                    val (cx, cy) = MiniWindowGeometry.clamp(x, y, mlp.width, mlp.height, sw, sh)
                    mlp.x = cx; mlp.y = cy
                    miniFraction = MiniWindowGeometry.fraction(cy, mlp.height, sh)
                    runCatching { wm.updateViewLayout(this@FloatingBallService.mini, mlp) }
                }
            }
        }
        val sizes = MiniWindowGeometry.sizes(resources.displayMetrics.density, 0, 0, ::dp)
        val lp = WindowManager.LayoutParams(sizes.compactW, sizes.compactH, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START }
        if (runCatching { wm.addView(m, lp) }.isFailure) return
        mini = m
        placeMini()
    }

    private fun placeMini() {
        val m = mini ?: return
        val v = view ?: return
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
        val mlp = m.layoutParams as? WindowManager.LayoutParams ?: return
        val (w, h) = screenSize(wm)
        val (x, y) = if (miniDetached) {
            MiniWindowGeometry.clamp(mlp.x, MiniWindowGeometry.yOf(miniFraction, mlp.height, h), mlp.width, mlp.height, w, h)
        } else {
            MiniWindowGeometry.docked(lp.x, lp.y, lp.width, lp.height, mlp.width, mlp.height, w, h, dp(6))
        }
        mlp.x = x; mlp.y = y
        runCatching { wm.updateViewLayout(m, mlp) }
    }

    /** Tap toggles compact/expanded around the window's center; drag moves it and release re-docks beside the ball. */
    private fun toggleMini() {
        val m = mini ?: return
        val mlp = m.layoutParams as? WindowManager.LayoutParams ?: return
        val (w, h) = screenSize(wm)
        val sizes = MiniWindowGeometry.sizes(resources.displayMetrics.density, w, h, ::dp)
        miniExpanded = !miniExpanded
        m.setExpanded(miniExpanded)
        val centerX = mlp.x + mlp.width / 2
        val centerY = mlp.y + mlp.height / 2
        mlp.width = if (miniExpanded) sizes.expandedW else sizes.compactW
        mlp.height = if (miniExpanded) sizes.expandedH else sizes.compactH
        miniFraction = MiniWindowGeometry.fraction(centerY - mlp.height / 2, mlp.height, h)
        if (miniDetached) {
            val (x, y) = MiniWindowGeometry.clamp(centerX - mlp.width / 2, MiniWindowGeometry.yOf(miniFraction, mlp.height, h), mlp.width, mlp.height, w, h)
            mlp.x = x; mlp.y = y
            miniFraction = MiniWindowGeometry.fraction(y, mlp.height, h)
            runCatching { wm.updateViewLayout(m, mlp) }
        } else placeMini()
        activeDisplayId?.let { followMini(it) }
    }

    /** Follows the background display; pauses while hidden and backs off on unchanged frames. */
    private fun followMini(displayId: Int?) {
        val wantWidth = if (miniExpanded) 480 else 240
        if (displayId == activeDisplayId && wantWidth == miniFrameWidth) return
        activeDisplayId = displayId
        miniFrameWidth = wantWidth
        miniJob?.cancel(); miniJob = null
        miniClosed = false
        miniStill = 0
        if (displayId != null && mini == null) addMini()
        if (displayId != null) {
            miniJob = scope.launch {
                while (true) {
                    if (mini?.visibility != View.VISIBLE || !miniOn) { delay(500); continue }
                    val jpeg = agentScreen.frame(displayId, miniFrameWidth)
                    if (jpeg != null) {
                        val stamp = jpeg.contentHashCode()
                        if (stamp != miniStamp) {
                            miniStamp = stamp
                            miniStill = 0
                            withContext(Dispatchers.Default) { mini?.setFrame(jpeg) }
                        }
                    } else mini?.setFrame(null)
                    if (mini?.visibility == View.VISIBLE && miniOn && miniStamp != 0) {
                        miniStill++
                        if (miniStill >= 4) { delay(1500); continue }
                    }
                    delay(500)
                }
            }
        } else mini?.setFrame(null)
        render()
    }

    private fun addCapsule() {
        val c = TextView(this).apply {
            setTextColor(0xFFFFFFFF.toInt())
            setSingleLine(); ellipsize = TextUtils.TruncateAt.END
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { setColor(CAPSULE_FILL) }
            visibility = View.GONE
            setOnClickListener { capsuleSession?.let { id -> go(TapTargets.capsule(id)) } }
        }
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, 0, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE, PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START }
        sizeCapsule(c, lp)
        if (runCatching { wm.addView(c, lp) }.isFailure) return
        capsule = c
        placeCapsule()
    }

    /** The capsule's text, padding, height and corners for the current [geo]; the text stays in sp (system font size). */
    private fun sizeCapsule(c: TextView, lp: WindowManager.LayoutParams) {
        c.setTextSize(TypedValue.COMPLEX_UNIT_SP, ballSize.textSp)
        c.setPadding(geo.capsulePadH, 0, geo.capsulePadH, 0)
        lp.height = geo.capsuleHeight(c.lineHeight.toFloat())
        (c.background as? GradientDrawable)?.cornerRadius = lp.height / 2f
    }

    /**
     * Applies [ballSize] (a settings change, or new density / font size) to the live overlays: the ball keeps
     * its edge and center height, and the capsule follows it.
     */
    private fun applySize() {
        val v = view ?: return
        val lp = v.layoutParams as? WindowManager.LayoutParams ?: return
        val old = lp.width
        geo = BallGeometry(ballSize, resources.displayMetrics.density)
        val (w, h) = screenSize(wm)
        val (x, y) = geo.resized(lp.x, lp.y, old, w, h)
        lp.width = geo.window; lp.height = geo.window; lp.x = x; lp.y = y
        v.setPadding(geo.inset, geo.inset, geo.inset, geo.inset)
        runCatching { wm.updateViewLayout(v, lp) }
        capsule?.let { c -> (c.layoutParams as? WindowManager.LayoutParams)?.let { sizeCapsule(c, it) } }
        placeCapsule()
        placeMini()
    }

    /** Beside the ball, on the side of the screen with room (the ball docks to an edge). */
    private fun placeCapsule() {
        val c = capsule ?: return
        val ball = view?.layoutParams as? WindowManager.LayoutParams ?: return
        val lp = c.layoutParams as? WindowManager.LayoutParams ?: return
        val (w, h) = screenSize(wm)
        val gap = geo.capsuleGap
        val onRight = ball.x + ball.width / 2 >= w / 2
        lp.gravity = Gravity.TOP or if (onRight) Gravity.END else Gravity.START
        lp.x = if (onRight) w - ball.x + gap else ball.x + ball.width + gap
        // The mini window and the capsule share the ball's free side; stack them instead of overlapping.
        val m = mini?.takeIf { it.visibility == View.VISIBLE }
        val mlp = m?.layoutParams as? WindowManager.LayoutParams
        lp.y = BallOverlayLayout.capsuleY(ball.y, ball.height, lp.height, mlp?.y, mlp?.height, dp(6), h)
        c.maxWidth = minOf(dp(240), w - ball.width - dp(32))
        runCatching { wm.updateViewLayout(c, lp) }
    }

    /** Icon-only quick actions on a single tap; NeedsYou still taps the capsule directly. */
    private fun toggleMenu() {
        if (menuOpen) { closeMenu(); return }
        if (view == null || inFront || shotHides > 0 || dragging || !Settings.canDrawOverlays(this)) return
        if (menu == null) {
            val m = BallMenu(this, listOf(
                Triple(R.drawable.dsw_panel_left_outline, R.string.ball_menu_open) { open() },
                Triple(R.drawable.dsw_camera_outline, R.string.ball_menu_screen) { sendScreen() },
                Triple(R.drawable.dsw_microphone_outline, R.string.ball_menu_voice) { openVoice() },
                Triple(R.drawable.dsw_new_chat_outline, R.string.new_session) { openNewSession() },
                Triple(R.drawable.dsw_close_outline, R.string.ball_menu_hide) { stopSelf() }
            )) { closeMenu() }
            val lp = WindowManager.LayoutParams(0, 0, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                PixelFormat.TRANSLUCENT).apply {
                gravity = Gravity.TOP or Gravity.START
                @SuppressLint("ClickableViewAccessibility")
                m.setOnTouchListener { _, e -> if (e.action == MotionEvent.ACTION_OUTSIDE) m.onOutsideTouch() else false }
            }
            if (runCatching { wm.addView(m, lp) }.isFailure) return
            menu = m
        }
        menuOpen = true
        placeMenu()
        menu?.visibility = View.VISIBLE
    }

    private fun closeMenu() {
        if (!menuOpen) return
        menuOpen = false
        menu?.visibility = View.GONE
    }

    private fun placeMenu() {
        val m = menu ?: return
        val ball = view?.layoutParams as? WindowManager.LayoutParams ?: return
        val lp = m.layoutParams as? WindowManager.LayoutParams ?: return
        val (sw, sh) = screenSize(wm)
        val (mw, mh) = m.size()
        lp.width = mw; lp.height = mh
        val (x, y) = BallMenu.position(ball.x, ball.y, ball.width, ball.height, mw, mh, sw, sh, dp(8))
        lp.x = x; lp.y = y
        runCatching { wm.updateViewLayout(m, lp) }
    }

    /** False when the overlay permission is gone: the service stops (the ball cannot be shown either). */
    private fun addBorder(): Boolean {
        if (!Settings.canDrawOverlays(this)) { stopSelf(); return false }
        val (w, h) = screenSize(wm)
        val lp = WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
            // Android 12+ passes touches through another app's overlay only when it is at most this opaque.
            if (Build.VERSION.SDK_INT >= 31) alpha = getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch
        }
        val b = ControlBorder(this).apply { visibility = View.GONE }
        if (runCatching { wm.addView(b, lp) }.isFailure) { stopSelf(); return false }
        border = b
        return true
    }

    /** The capsule follows one conversation ([AgentStatus.focus]); when it ends, its outcome shows for a moment. */
    private suspend fun followStatus() {
        var focused: String? = null
        store.status.map { AgentStatus.focus(it, focused) }.distinctUntilChanged().collectLatest { id ->
            val prev = focused
            focused = id
            if (id == null) {
                val end = prev?.let { AgentStatus.of(store.state(it).value, false) as? CapsuleStatus.Ended }
                if (prev != null && end != null) { showCapsule(prev, end, null); delay(AgentStatus.ENDED_MS) }
                showCapsule(null, null, null)
                return@collectLatest
            }
            combine(store.state(id), agentScreen.displays.map { id in it }) { live, agent -> AgentStatus.of(live, agent) }
                .distinctUntilChanged()
                .map { st -> st to (st as? CapsuleStatus.Working)?.takeIf { it.background }?.let { backgroundApp(id) } }
                .flowOn(Dispatchers.Default)
                .collect { (st, app) -> showCapsule(id, st, app) }
        }
    }

    private fun backgroundApp(sessionId: String): String? =
        agentScreen.current(sessionId)?.let { d -> runCatching { DshAccessibilityService.instance?.packageOn(d) }.getOrNull() }?.let(agentScreen::label)

    private fun showCapsule(sessionId: String?, status: CapsuleStatus?, app: String?) {
        val c = capsule ?: return
        capsuleSession = sessionId.takeIf { status != null }
        if (status != null) {
            c.text = capsuleText(status, app)
            c.contentDescription = c.text
            (c.background as? GradientDrawable)?.setStroke(dp(1), when (status) {
                is CapsuleStatus.NeedsYou -> COLOR_NEEDS_YOU
                is CapsuleStatus.Working -> COLOR_WORKING
                is CapsuleStatus.Ended -> when (status.end) {
                    CapsuleStatus.End.Done -> COLOR_DONE; CapsuleStatus.End.Stopped -> COLOR_STOPPED; CapsuleStatus.End.Failed -> COLOR_FAILED
                }
            })
            placeCapsule()
        }
        render()
    }

    private fun capsuleText(s: CapsuleStatus, app: String?): String = when (s) {
        is CapsuleStatus.NeedsYou -> when (s.need) {
            CapsuleStatus.Need.Permission -> getString(R.string.status_needs_you, getString(R.string.status_permission))
            CapsuleStatus.Need.Approval -> s.detail?.let { getString(R.string.status_needs_you, getString(R.string.status_approve, getString(ToolPresentation.info(it).title))) }
            else -> s.detail?.takeIf { it.isNotBlank() }?.let { getString(R.string.status_needs_you, it.lineSequence().first()) }
        } ?: getString(R.string.ball_needs_you)
        is CapsuleStatus.Working -> {
            val step = s.step?.let(::stepText)
            when {
                s.background && app != null -> if (step != null) getString(R.string.status_background_step, app, step) else getString(R.string.status_background, app)
                else -> step ?: getString(R.string.status_thinking)
            }
        }
        // A finished task says what it produced (已设 07:30 闹钟) rather than just 已完成.
        is CapsuleStatus.Ended -> s.result?.let { io.github.jackwener.dsh.feature.conversation.cards.CardText.summary(this, it) } ?: getString(when (s.end) {
            CapsuleStatus.End.Done -> R.string.turn_done; CapsuleStatus.End.Stopped -> R.string.turn_stopped; CapsuleStatus.End.Failed -> R.string.status_failed
        })
    }

    /** The conversation row's wording: tool title plus its one-line summary (点击 “提交订单”). */
    private fun stepText(t: Block.Tool): String {
        val title = getString(ToolPresentation.info(t.name).title)
        return ToolPresentation.summary(this, t)?.lineSequence()?.firstOrNull()?.takeIf { it.isNotBlank() }?.let { "$title $it" } ?: title
    }

    /** The border shows while a turn operates the user's own screen ([AgentStatus.borderUntil]). */
    private suspend fun followControl() {
        var onMain = emptyMap<Long, LiveCall>()
        val lastActed = HashMap<String, Long>()
        combine(hub.liveCalls, store.status, ::Pair).collectLatest { (calls, status) ->
            val now = SystemClock.elapsedRealtime()
            onMain.filterKeys { it !in calls }.values.filter { it.acts && it.sessionId.isNotEmpty() }
                .forEach { lastActed[it.sessionId.substringBefore('/')] = now }
            onMain = calls.filterValues { it.mainScreen }
            val roots = AgentStatus.roots(status)
            lastActed.keys.retainAll { roots[it] == RowStatus.Running }
            while (true) {
                val until = AgentStatus.borderUntil(calls.values, lastActed, status, SystemClock.elapsedRealtime())
                if (controlling != (until != null)) { controlling = until != null; render() }
                if (until == null || until == Long.MAX_VALUE) break
                delay(until - SystemClock.elapsedRealtime())
            }
        }
    }

    /**
     * Runs [capture] with every overlay hidden; waits until they have been hidden a frame's worth
     * (only when something was on screen; a capture joining one in progress waits out the same moment).
     */
    private suspend fun <T> hidingOverlays(capture: suspend () -> T): T {
        // withContext can be cancelled on its way back after the block ran: the count is undone whenever it was taken.
        var counted = false
        try {
            val wait = withContext(Dispatchers.Main.immediate) {
                if (shotHides++ == 0) hiddenAt = if (listOfNotNull(view, capsule, mini, border).any { it.visibility == View.VISIBLE }) SystemClock.elapsedRealtime() else 0L
                counted = true
                render()
                if (hiddenAt == 0L) 0L else hiddenAt + SHOT_HIDE_MS - SystemClock.elapsedRealtime()
            }
            if (wait > 0) delay(wait)
            return capture()
        } finally {
            if (counted) withContext(NonCancellable + Dispatchers.Main.immediate) { shotHides--; render() }
        }
    }

    private fun show(waiting: String?, running: Boolean) {
        val v = view ?: return
        v.setImageResource(when { waiting != null -> R.drawable.ic_ball_attention; running -> R.drawable.ic_ball_working; else -> R.drawable.ic_ball })
        v.contentDescription = getString(when { waiting != null -> R.string.ball_needs_you; running -> R.string.ball_working; else -> R.string.app_name })
        if (running && waiting == null) {
            if (pulse == null) pulse = ObjectAnimator.ofFloat(v, View.ALPHA, 0.85f, 0.45f).apply {
                duration = 900; repeatMode = ValueAnimator.REVERSE; repeatCount = ValueAnimator.INFINITE; start()
            }
        } else {
            pulse?.cancel(); pulse = null
            v.alpha = 0.85f
        }
    }

    /** Captures the main screen (screenshot without the ball, plus its text) and opens the quick panel with it attached. */
    private fun sendScreen() {
        closeMenu()
        if (view == null) return
        scope.launch {
            val out = quickCapture.capture()
            if (out.ok) {
                ActivityStarts.start(this@FloatingBallService, Intent(this@FloatingBallService, QuickActivity::class.java).putExtra(QuickActivity.EXTRA_SCREEN, true))
                return@launch
            }
            val msg = when (out.failure) {
                QuickScreenCapture.Failure.Protected -> R.string.ball_screen_protected
                QuickScreenCapture.Failure.RedactionFailed -> R.string.ball_screen_redaction_failed
                QuickScreenCapture.Failure.ChannelUnavailable -> R.string.ball_screen_channel_unavailable
                else -> R.string.ball_screen_unavailable
            }
            Toast.makeText(this@FloatingBallService, msg, Toast.LENGTH_SHORT).show()
            if (out.failure != QuickScreenCapture.Failure.Protected) open()
        }
    }

    /** Full window size (displayMetrics excludes insets on some devices, which pushed the ball half off-screen). */
    private fun screenSize(wm: WindowManager): Pair<Int, Int> =
        if (android.os.Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.let { it.width() to it.height() }
        else android.util.DisplayMetrics().also { @Suppress("DEPRECATION") wm.defaultDisplay.getRealMetrics(it) }.let { it.widthPixels to it.heightPixels }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (view == null) return
        // Rotation / fold re-docks the ball; a density or system font size change re-measures it and the capsule.
        applySize()
        val (w, h) = screenSize(wm)
        border?.let { b -> (b.layoutParams as? WindowManager.LayoutParams)?.let { blp -> blp.width = w; blp.height = h; runCatching { wm.updateViewLayout(b, blp) } } }
    }

    /** A tap: the conversation waiting for the user or running in the quick panel (never a new one, #39), else the plain summon. */
    private fun open() { closeMenu(); go(TapTargets.ball(store.status.value, capsuleSession)) }

    private fun openNewSession() {
        closeMenu()
        ActivityStarts.start(this, Intent(this, QuickActivity::class.java).putExtra(QuickActivity.EXTRA_NEW_SESSION, true))
    }

    private fun go(target: TapTarget) = ActivityStarts.start(this, Intent(this, QuickActivity::class.java).apply {
        target.sessionId?.let { putExtra(QuickActivity.EXTRA_SESSION, it) }
    })

    private fun openVoice() {
        closeMenu()
        ActivityStarts.start(this, Intent(this, QuickActivity::class.java).putExtra(QuickActivity.EXTRA_VOICE, true))
    }

    override fun onDestroy() {
        destroyed = true
        if (active === this) active = null
        holdJob?.cancel(); holdJob = null
        miniJob?.cancel(); miniJob = null
        singleTapCb?.let { view?.removeCallbacks(it) }; singleTapCb = null
        scope.cancel()
        pulse?.cancel(); pulse = null
        borderPulse?.cancel(); borderPulse = null
        ProcessLifecycleOwner.get().lifecycle.removeObserver(appInFront)
        val wm = getSystemService(WindowManager::class.java)
        listOfNotNull(view, capsule, mini, menu, border).forEach { runCatching { wm.removeView(it) } }
        view = null; capsule = null; mini = null; menu = null; border = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    /** Thin glowing frame along the screen edges; draws only, never takes input or accessibility focus. */
    private class ControlBorder(context: Context) : View(context) {
        private val density = resources.displayMetrics.density
        private val glow = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE; strokeWidth = 10 * density; color = COLOR_WORKING; alpha = 120
            maskFilter = BlurMaskFilter(6 * density, BlurMaskFilter.Blur.NORMAL)
        }
        private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3 * density; color = COLOR_WORKING }

        init { importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }

        override fun onDraw(canvas: Canvas) {
            // Follow the display's rounded corners where the system reports them (Android 12+).
            val r = (if (Build.VERSION.SDK_INT >= 31) rootWindowInsets?.getRoundedCorner(RoundedCorner.POSITION_TOP_LEFT)?.radius?.toFloat() else null)
                ?: (16 * density)
            val i = line.strokeWidth / 2
            canvas.drawRoundRect(i, i, width - i, height - i, r, r, glow)
            canvas.drawRoundRect(i, i, width - i, height - i, r, r, line)
        }
    }

    companion object {
        private const val SHOT_HIDE_MS = 120L
        private const val CAPSULE_FILL = 0xE60F1115.toInt()
        private const val COLOR_WORKING = 0xFF4176E6.toInt()
        private const val COLOR_NEEDS_YOU = 0xFFF59E0B.toInt()
        private const val COLOR_DONE = 0xFF22C55E.toInt()
        private const val COLOR_STOPPED = 0xFF9CA3AF.toInt()
        private const val COLOR_FAILED = 0xFFEF4444.toInt()

        /** The running service (cleared in onDestroy). */
        @SuppressLint("StaticFieldLeak")
        @Volatile private var active: FloatingBallService? = null

        /** Runs [capture] (a picture of the user's screen) with the ball, capsule and border hidden. */
        suspend fun <T> withoutOverlays(capture: suspend () -> T): T {
            val s = active ?: return capture()
            return s.hidingOverlays(capture)
        }

        fun setEnabled(context: Context, on: Boolean) {
            val i = Intent(context, FloatingBallService::class.java)
            if (on && Settings.canDrawOverlays(context)) runCatching { context.startForegroundService(i) } else context.stopService(i)
        }
    }
}
