package io.github.jackwener.dsh.service

import android.app.KeyguardManager
import android.content.Context
import android.graphics.Rect
import android.graphics.PixelFormat
import android.hardware.input.InputManager
import android.os.Build
import android.os.PowerManager
import android.util.Log
import android.view.Gravity
import android.view.WindowManager
import dagger.Lazy
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.ScreenPrivacy
import io.github.jackwener.dsh.core.capability.UiElement
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.proactive.ProactivePolicy
import io.github.jackwener.dsh.core.session.SessionModels
import io.github.jackwener.dsh.core.session.SessionTitles
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

@EntryPoint
@InstallIn(SingletonComponent::class)
interface ProactiveEntryPoint { fun proactive(): ProactiveCoordinator }

/** Static funnel from [DshAccessibilityService] (not Hilt-injected) into [ProactiveCoordinator]. */
object ProactiveEvents {
    @Volatile private var hub: ProactiveCoordinator? = null

    fun init(context: Context) { hub = EntryPointAccessors.fromApplication(context, ProactiveEntryPoint::class.java).proactive() }
    fun pulse() { runCatching { hub?.onPulse() } }
    fun hideAll() { runCatching { hub?.onOverlaysGone() } }
}

/**
 * B07 只读主动引导: one pipeline, two trigger semantics. Guide (QuickActivity, explicit) and
 * companion (settings + floating ball, screen-stable salience) both end in a read-only model
 * suggestion via `android/proactive/suggest` and, on adoption, a click-through highlight the user
 * taps themselves. Nothing here executes: no gestures, no text input, no agent session — every
 * gate lives in [ProactivePolicy]; the RPC contract is ENGINE-CONTRACT.md Q-27③.
 */
@Singleton
class ProactiveCoordinator @Inject constructor(
    @ApplicationContext private val context: Context,
    private val settings: SettingsRepository,
    private val engine: Lazy<EngineManager>,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var stats = ProactivePolicy.decode(settings.currentCached()?.proactiveStats)
    private var pulseJob: Job? = null
    private var chip: ProactiveChip? = null
    private var chipTimeout: Job? = null
    private var highlight: ProactiveHighlight? = null
    private var highlightJob: Job? = null

    /** One shown suggestion: package, the snapshot's app-window indexes, and the target's identity at show time. */
    data class Active(
        val pkg: String,
        val say: String,
        val why: String?,
        val target: Int?,
        val targetIdentity: String?,
        val original: List<Int>,
    )

    init {
        // The chip is a companion surface: switching the setting (or the ball) off takes it down at once.
        settings.settings.map { it.proactiveEnabled to it.floatingBall }.distinctUntilChanged().onEach { (on, ball) ->
            if (!on || !ball) { hideChip(); hideHighlight() }
        }.launchIn(scope)
    }

    fun onOverlaysGone() { hideChip(); hideHighlight() }

    /** Screen content settled in the foreground app; re-arm the 1.5 s stability window. */
    fun onPulse() {
        val st = settings.currentCached() ?: return
        if (!st.proactiveEnabled || !st.floatingBall) return
        pulseJob?.cancel()
        pulseJob = scope.launch { delay(ProactivePolicy.STABLE_MS); consider(st) }
    }

    // ---- companion ----

    private suspend fun consider(st: Settings) {
        if (chip != null || highlight != null) return
        val svc = DshAccessibilityService.instance ?: return
        val screenOn = context.getSystemService(PowerManager::class.java)?.isInteractive == true
        val locked = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
        val snap = svc.snapshot()
        val pkg = snap.packageName ?: return
        val now = System.currentTimeMillis()
        val salience = ProactivePolicy.Salience(
            companionOn = st.proactiveEnabled, ballOn = st.floatingBall, screenOn = screenOn, locked = locked,
            pkg = pkg, self = context.packageName, imeShown = svc.imeShown(),
            focusedEditable = snap.elements.any { "focused" in it.flags && "edit" in it.flags },
            password = ProactivePolicy.hasPasswordField(snap.elements),
            blocked = ScreenPrivacy.isBlocked(pkg, st.screenBlocked), pending = false,
            never = st.proactiveNever, budget = stats.budget, stableMs = ProactivePolicy.STABLE_MS, now = now,
        )
        if (!ProactivePolicy.salient(salience)) return
        val regexes = ScreenPrivacy.compile(ScreenPrivacy.effectivePatterns(st.screenRedactionPatterns, st.screenRedactionByApp, pkg))
        val payload = ProactivePolicy.payload(snap.elements, regexes)
        if (payload.isEmpty()) return
        val res = request(st, ProactivePolicy.MODE_COMPANION, pkg, goal = null, payload) ?: return
        val s = ProactivePolicy.parse(res, payload.indices) ?: return
        val originals = originalIndexes(snap.elements)
        val active = Active(pkg, s.say, s.why, s.target,
            s.target?.let { t -> originals.getOrNull(t)?.let { snap.elements[it].identity } }, originals)
        stats = ProactivePolicy.bump(stats, ProactivePolicy.MODE_COMPANION, pkg, ProactivePolicy.SHOWN)
            .copy(budget = ProactivePolicy.onShown(stats.budget, now))
        persist()
        showChip(active)
    }

    private fun showChip(active: Active) {
        hideChip()
        val svc = DshAccessibilityService.instance ?: return
        val wm = svc.getSystemService(WindowManager::class.java)
        val view = ProactiveChip(svc, active.say, listOf(
            R.string.proactive_chip_adopt to { adopt(active) },
            R.string.proactive_chip_ignore to { ignore(active.pkg) },
            R.string.proactive_chip_never to { never(active.pkg) },
        ))
        val bounds = screenBounds()
        view.constrain(bounds.width())
        val (w, h) = view.size()
        val lp = WindowManager.LayoutParams(w, h, WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            if (Build.VERSION.SDK_INT >= 30) fitInsetsTypes = 0
            x = 0; y = bounds.top + dp(52)
        }
        if (runCatching { wm.addView(view, lp) }.isFailure) return
        chip = view
        chipTimeout = scope.launch {
            delay(ProactivePolicy.CHIP_TIMEOUT_MS)
            if (chip === view) ignore(active.pkg)
        }
    }

    private fun hideChip() {
        val v = chip ?: return
        chip = null
        chipTimeout?.cancel()
        DshAccessibilityService.instance?.let { svc -> runCatching { svc.getSystemService(WindowManager::class.java).removeView(v) } }
    }

    /** Adoption re-checks the page: same package, target still there and not secret, then the frame. */
    private fun adopt(active: Active) {
        hideChip()
        val snap = DshAccessibilityService.instance?.snapshot() ?: return
        val node = validTarget(snap, active.pkg, active.target, active.targetIdentity) ?: return
        val bounds = Rect().also(node::getBoundsInScreen)
        if (bounds.isEmpty) return
        stats = ProactivePolicy.bump(stats, ProactivePolicy.MODE_COMPANION, active.pkg, ProactivePolicy.ADOPTED)
            .copy(budget = ProactivePolicy.onAdopted(stats.budget))
        persist()
        showHighlight(bounds)
    }

    private fun ignore(pkg: String) {
        hideChip()
        val now = System.currentTimeMillis()
        stats = ProactivePolicy.bump(stats, ProactivePolicy.MODE_COMPANION, pkg, ProactivePolicy.IGNORED)
            .copy(budget = ProactivePolicy.onIgnored(stats.budget, now))
        persist()
    }

    private fun never(pkg: String) {
        hideChip()
        stats = ProactivePolicy.bump(stats, ProactivePolicy.MODE_COMPANION, pkg, ProactivePolicy.NEVER)
        persist()
        scope.launch { settings.setProactiveNever(settings.current().proactiveNever + ProactivePolicy.neverKey(pkg)) }
    }

    private fun showHighlight(bounds: Rect) {
        hideHighlight()
        val svc = DshAccessibilityService.instance ?: return
        val wm = svc.getSystemService(WindowManager::class.java)
        val view = ProactiveHighlight(svc)
        val lp = WindowManager.LayoutParams(bounds.width(), bounds.height(), WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            x = bounds.left; y = bounds.top
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            // Android 12+ lets touches pass an overlay only while it is at most this opaque.
            if (Build.VERSION.SDK_INT >= 31) alpha = context.getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch
        }
        if (runCatching { wm.addView(view, lp) }.isFailure) return
        highlight = view
        highlightJob = scope.launch {
            delay(ProactivePolicy.HIGHLIGHT_MS)
            hideHighlight()
        }
    }

    private fun hideHighlight() {
        val v = highlight ?: return
        highlight = null
        highlightJob?.cancel()
        DshAccessibilityService.instance?.let { svc -> runCatching { svc.getSystemService(WindowManager::class.java).removeView(v) } }
    }

    // ---- guide (QuickActivity) ----

    /** Guide outcome. [Guide.Unavailable] covers every honest failure (a11y off, engine off, model error, sensitive page). */
    sealed interface Guide {
        data class Suggestion(val pkg: String, val say: String, val target: Int?, val why: String?, val targetIdentity: String?) : Guide
        data object None : Guide
        data object Unavailable : Guide
    }

    suspend fun guide(goal: String): Guide {
        val svc = DshAccessibilityService.instance ?: return Guide.Unavailable
        val st = settings.current()
        val snap = svc.snapshot()
        val pkg = snap.packageName ?: return Guide.Unavailable
        if (ProactivePolicy.excluded(pkg, context.packageName) || ProactivePolicy.hasPasswordField(snap.elements) ||
            ScreenPrivacy.isBlocked(pkg, st.screenBlocked)) return Guide.Unavailable
        val regexes = ScreenPrivacy.compile(ScreenPrivacy.effectivePatterns(st.screenRedactionPatterns, st.screenRedactionByApp, pkg))
        val payload = ProactivePolicy.payload(snap.elements, regexes)
        if (payload.isEmpty()) return Guide.Unavailable
        val res = request(st, ProactivePolicy.MODE_GUIDE, pkg, goal, payload) ?: return Guide.Unavailable
        val s = ProactivePolicy.parse(res, payload.indices) ?: return Guide.None
        val originals = originalIndexes(snap.elements)
        return Guide.Suggestion(pkg, s.say, s.target, s.why,
            s.target?.let { t -> originals.getOrNull(t)?.let { snap.elements[it].identity } })
    }

    /** 指给我看 from the guide card: validate, then frame the node. [onInvalidated] keeps the panel open. */
    fun adoptGuide(s: Guide.Suggestion, onValidated: () -> Unit, onInvalidated: () -> Unit) {
        val svc = DshAccessibilityService.instance
        if (svc == null) { onInvalidated(); return }
        val node = validTarget(svc.snapshot(), s.pkg, s.target, s.targetIdentity)
        val bounds = node?.let { Rect().also(it::getBoundsInScreen) }
        if (bounds == null || bounds.isEmpty) { onInvalidated(); return }
        stats = ProactivePolicy.bump(stats, ProactivePolicy.MODE_GUIDE, s.pkg, ProactivePolicy.ADOPTED)
        persist()
        showHighlight(bounds)
        onValidated()
    }

    /** Closing the guide card only records the ignore (guide is user-initiated; no never entries, §3.1). */
    fun guideDismissed(pkg: String) {
        stats = ProactivePolicy.bump(stats, ProactivePolicy.MODE_GUIDE, pkg, ProactivePolicy.IGNORED)
        persist()
    }

    // ---- internals ----

    /** The node behind a suggestion, re-checked on the *current* snapshot: same package, no password on the page, same element. */
    private fun validTarget(snap: ScreenSnapshot, pkg: String, target: Int?, identity: String?) =
        target?.takeIf {
            snap.packageName == pkg && !ProactivePolicy.hasPasswordField(snap.elements) && identity != null
        }?.let { t -> originalIndexes(snap.elements).getOrNull(t) }
            ?.takeIf { snap.elements[it].identity == identity }
            ?.let { snap.nodes.getOrNull(it) }

    private suspend fun request(st: Settings, mode: String, pkg: String, goal: String?, payload: List<ProactivePolicy.Element>): JsonObject? {
        // The engine must already be up: a suggestion never starts it (§5).
        val peer = engine.get().sdkIfReady() ?: return null
        val pinned = SessionTitles.pinned(st)
        val route = runCatching { engine.get().sessionRoute(pinned ?: SessionModels.default(st)) }.getOrNull() ?: return null
        return try {
            withTimeout(RPC_TIMEOUT_MS) {
                peer.request(METHOD, buildJsonObject {
                    put("provider", route.provider)
                    put("model", route.model)
                    pinned?.let { put("reasoningEffort", SessionTitles.effort(st)) }
                    put("mode", mode)
                    goal?.takeIf { it.isNotBlank() }?.let { put("goal", it.take(GOAL_MAX)) }
                    put("locale", Locale.getDefault().toLanguageTag())
                    put("packageName", pkg)
                    put("elements", ProactivePolicy.elementsJson(payload))
                })
            } as? JsonObject
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "proactive suggest failed", e)
            null
        }
    }

    private fun persist() {
        val s = stats
        scope.launch { settings.setProactiveStats(ProactivePolicy.encode(s)) }
    }

    /** App-window element indexes of a snapshot (the payload's ids point into this list). */
    private fun originalIndexes(elements: List<UiElement>): List<Int> =
        elements.withIndex().filter { !it.value.system }.map { it.index }

    private fun screenBounds(): Rect {
        val m = DshAccessibilityService.instance?.resources?.displayMetrics ?: context.resources.displayMetrics
        return Rect(0, 0, m.widthPixels, m.heightPixels)
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).toInt()

    companion object {
        private const val TAG = "ProactiveCoordinator"
        const val METHOD = "android/proactive/suggest"
        private const val RPC_TIMEOUT_MS = 35_000L
        private const val GOAL_MAX = 500
    }
}
