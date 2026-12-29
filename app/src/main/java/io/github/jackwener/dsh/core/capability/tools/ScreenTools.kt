package io.github.jackwener.dsh.core.capability.tools

import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
import android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Base64
import android.util.DisplayMetrics
import android.view.Display
import android.view.accessibility.AccessibilityNodeInfo
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.capability.ActionGuard
import io.github.jackwener.dsh.core.capability.ActionOutcome
import io.github.jackwener.dsh.core.capability.AgentScreen
import io.github.jackwener.dsh.core.capability.AppKnowledge
import io.github.jackwener.dsh.core.capability.CallContext
import io.github.jackwener.dsh.core.capability.CoordinateGate
import io.github.jackwener.dsh.core.capability.Card
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.Frame
import io.github.jackwener.dsh.core.capability.InvalidArgsException
import io.github.jackwener.dsh.core.capability.LimitNotice
import io.github.jackwener.dsh.core.capability.OcrLine
import io.github.jackwener.dsh.core.capability.OcrException
import io.github.jackwener.dsh.core.capability.OutwardAction
import io.github.jackwener.dsh.core.capability.PermissionMissingException
import io.github.jackwener.dsh.core.capability.SchemaBuilder
import io.github.jackwener.dsh.core.capability.ScreenDiff
import io.github.jackwener.dsh.core.capability.ScreenFocus
import io.github.jackwener.dsh.core.capability.ScreenOcr
import io.github.jackwener.dsh.core.capability.ScreenPrivacy
import io.github.jackwener.dsh.core.capability.ScreenSpot
import io.github.jackwener.dsh.core.capability.ScreenTarget
import io.github.jackwener.dsh.core.capability.ScreenAccess
import io.github.jackwener.dsh.core.capability.StableIds
import io.github.jackwener.dsh.core.capability.TextInput
import io.github.jackwener.dsh.core.capability.Tool
import io.github.jackwener.dsh.core.capability.ToolChannel
import io.github.jackwener.dsh.core.capability.ToolDescriptor
import io.github.jackwener.dsh.core.capability.ToolResult
import io.github.jackwener.dsh.core.capability.ToolSet
import io.github.jackwener.dsh.core.capability.bool
import io.github.jackwener.dsh.core.capability.int
import io.github.jackwener.dsh.core.capability.reqStr
import io.github.jackwener.dsh.core.capability.str
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.platform.DeviceShell
import io.github.jackwener.dsh.core.platform.ControlMode
import io.github.jackwener.dsh.core.platform.ShellResult
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.core.session.TakeoverAnswer
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.service.DshAccessibilityService
import io.github.jackwener.dsh.service.ScreenSnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonObject
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.hypot

/**
 * Reading and operating a screen through the accessibility service (Shizuku `input` as fallback):
 * the conversation's agent screen when it has one (AgentScreen), else the user's screen. Element ids
 * are stable across reads, reads after an action only send what changed, and every action reports
 * its measured effect (docs/AGENT-SCREEN-V2.md §3).
 */
@Singleton
class ScreenTools @Inject constructor(
    @ApplicationContext private val context: Context,
    private val deviceShell: DeviceShell,
    private val textInput: TextInput,
    private val sessions: dagger.Lazy<SessionStore>,
    private val agent: AgentScreen,
    private val ocr: ScreenOcr,
    private val screenAccess: ScreenAccess,
    private val knowledge: AppKnowledge,
    private val guard: ActionGuard,
    private val settings: SettingsRepository,
    private val coordinateGate: CoordinateGate,
) : ToolSet {
    /** What the model has seen of one screen of one conversation. */
    private class View {
        val ids = StableIds()
        /** The last read sent to the model: the base of the next diff. */
        @Volatile var shown: Frame? = null
        @Volatile var reads = 0
        @Volatile var ocr: List<OcrLine> = emptyList()
        /** Local neighbourhood fingerprint of each `t<n>` from the observation it came from. */
        @Volatile var ocrSpots: Map<Int, Long> = emptyMap()
        @Volatile var ocrGeneration = 0
        @Volatile var lastPackage: String? = null
    }
    private val views = ConcurrentHashMap<String, View>()
    private fun view(call: CallContext, d: Int) = views.getOrPut("${call.sessionId.substringBefore('/')}|$d") { View() }

    /**
     * Read-only lookup of the last structural frame's `[eN]` element for approval-time target
     * classification. Returns null when no current frame exists for this display, so an unresolved
     * target always keeps the full card.
     */
    fun targetOf(sessionId: String, displayId: Int, node: String): Pair<io.github.jackwener.dsh.core.capability.Frame, io.github.jackwener.dsh.core.capability.UiElement>? {
        val id = StableIds.normalize(node)
        val frame = views["${sessionId.substringBefore('/')}|$displayId"]?.ids?.latest ?: return null
        val i = frame.indexOf(id) ?: return null
        val element = frame.elements.getOrNull(i) ?: return null
        return frame to element
    }

    /** The selected phone-control channel; a preference only, never an approval or privacy bypass. */
    private fun controlMode(): ControlMode = screenAccess.mode()

    /** A live snapshot with stable ids assigned; [via] says which structural backend produced it. */
    private class Read(val snap: ScreenSnapshot, val frame: Frame, val via: String)

    private fun svc() = DshAccessibilityService.instance ?: throw PermissionMissingException("Accessibility service (DSH screen control)")

    /**
     * Structural read: the accessibility tree when enabled, otherwise `uiautomator dump --windows`
     * through the shell user, parsed for the requested display only (so the agent's background
     * screen gets its own node tree without ever falling back to display 0). Null when no
     * structure exists; callers fall back to OCR or say so honestly.
     */
    private suspend fun read(call: CallContext, d: Int, fresh: Boolean = false): Read? {
        val s = screenAccess.structure(d, fresh).structure ?: return null
        return Read(s.snap, view(call, d).ids.assign(s.snap.packageName, s.snap.elements), s.via)
    }

    private fun clickable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var cur: AccessibilityNodeInfo? = n
        repeat(6) { if (cur == null || cur!!.isClickable) return cur; cur = cur!!.parent }
        return null
    }

    private suspend fun settle() = delay(400)

    private fun metrics(displayId: Int): DisplayMetrics = DisplayMetrics().also { m ->
        val dm = context.getSystemService(DisplayManager::class.java)
        val d = dm.getDisplay(displayId) ?: dm.getDisplay(Display.DEFAULT_DISPLAY)
        @Suppress("DEPRECATION") d.getRealMetrics(m)
    }

    private fun where(t: ScreenTarget) = if (t.agent) "agent screen" else "user's screen"

    private fun header(f: Frame, t: ScreenTarget, g: Int, via: String? = null) = metrics(t.displayId).let {
        "App: ${f.packageName} · read #$g · ${where(t)} ${it.widthPixels}x${it.heightPixels} px" +
            " · coordinates are relative to ${if (t.agent) "this agent screen (not the user's screen)" else "the user's screen"}, origin top-left" +
            (via?.let { " · via $it" } ?: "")
    }

    private fun body(f: Frame, max: Int): String {
        val text = f.render().ifBlank { return "(no readable elements; try screen_capture, or screen_read with ocr: true)" }
        if (text.length <= max) return text
        val cut = text.lastIndexOf('\n', max).takeIf { it > 0 } ?: max
        val hidden = text.substring(cut).count { it == '\n' }
        return text.substring(0, cut) + "\n…(truncated: $hidden more elements; use screen_scroll or screen_read for the full list)"
    }

    /**
     * Sends [r] in full and makes it the base of the next diff. Adds recognized text when the tree
     * has too little ([forceOcr]: always), and app knowledge the first time the conversation is in an app.
     */
    private suspend fun full(call: CallContext, t: ScreenTarget, r: Read, max: Int, forceOcr: Boolean): String {
        val v = view(call, t.displayId)
        val g = ++v.reads
        if (r.frame.packageName != null || r.frame.elements.isNotEmpty()) v.shown = r.frame
        return "${header(r.frame, t, g, r.via)}\n${body(r.frame, max)}" + ocrSection(t, r.frame, v, forceOcr) + visit(call, t, r.frame)
    }

    /** Text recognition fallback (§3.3); also resets the `t` ids when not run. */
    private suspend fun ocrSection(t: ScreenTarget, f: Frame, v: View, force: Boolean): String {
        if (!force && f.readableCount >= ScreenOcr.SPARSE) { clearOcr(v); return "" }
        val bmp = screenshot(t)
        if (bmp == null) { clearOcr(v); return if (force) "\n(text recognition unavailable: no screenshot of this screen)" else "" }
        if (ScreenAccess.isBlank(bmp)) { clearOcr(v); return if (force) "\n(text recognition skipped: the page is protected)" else "" }
        val lines = runCatching { ocr.read(bmp) }.getOrElse { clearOcr(v); return "\n(text recognition failed: ${it.message})" }
        val st = settings.current()
        val safe = ScreenPrivacy.redactLines(lines, ScreenPrivacy.effectivePatterns(st.screenRedactionPatterns, st.screenRedactionByApp, f.packageName))
        storeOcr(v, bmp, safe)
        if (safe.isEmpty()) return "\n-- text recognized from the screenshot: none --"
        return "\n-- text recognized from the screenshot (tap with node \"t<n>\") --\n" + ScreenOcr.render(safe)
    }

    private fun clearOcr(v: View) {
        v.ocr = emptyList()
        v.ocrSpots = emptyMap()
    }

    private fun storeOcr(v: View, bmp: Bitmap, lines: List<OcrLine>) {
        v.ocr = lines
        v.ocrSpots = lines.withIndex().associate { (i, l) -> (i + 1) to ocr.spotKey(bmp, l.x, l.y) }
        v.ocrGeneration++
    }

    /** First time in an app: its usage knowledge, if any. The agent screen also mutes apps that arrive on it. */
    private suspend fun visit(call: CallContext, t: ScreenTarget, f: Frame): String {
        val v = view(call, t.displayId)
        val pkg = f.packageName ?: return ""
        if (pkg == v.lastPackage) return ""
        v.lastPackage = pkg
        if (t.agent) agent.mute(call.sessionId, pkg)
        return knowledge.firstVisitNotice(call.sessionId, pkg)?.let { "\n\n$it" } ?: ""
    }

    private suspend fun screenshot(t: ScreenTarget): Bitmap? = screenAccess.screenshot(t)

    /** No accessibility service: read the screen through a shell/agent-screen screenshot plus OCR. */
    private suspend fun ocrRead(call: CallContext, t: ScreenTarget): ToolResult {
        val bmp = screenshot(t) ?: return ToolResult.error("accessibility_required",
            "No structural read and no screenshot channel is available" +
                (screenAccess.lastError?.let { " ($it)" } ?: "") +
                "; enable the DSH accessibility service or check the Shizuku/ADB channel for the shell structure fallback.")
        if (ScreenAccess.isBlank(bmp)) return protectedScreen(call, t, "screen_read")
        val lines = try {
            ocr.read(bmp)
        } catch (e: OcrException) {
            return ToolResult.error(e.reason, "${e.message} Call screen_read again to retry.")
        }
        val st = settings.current()
        val pkg = packageOf(t.displayId)
        val safe = ScreenPrivacy.redactLines(lines,
            ScreenPrivacy.effectivePatterns(st.screenRedactionPatterns, st.screenRedactionByApp, pkg))
        val v = view(call, t.displayId)
        val textBefore = v.ocr.map { it.text }
        v.shown = null // no structural base for a diff until a structural read succeeds
        val g = ++v.reads
        if (pkg != null) v.lastPackage = pkg
        storeOcr(v, bmp, safe)
        val text = if (safe.isEmpty()) "(no text recognized; no accessibility service)"
            else "-- text recognized from the screenshot (tap with node \"t<n>\") --\n" + ScreenOcr.render(safe)
        val why = screenAccess.lastError?.let { "\n(no structural read: $it)" } ?: ""
        return ToolResult.text("(no structural read; OCR fallback; read #$g)$why\n$text")
            .withOutcome(if (textBefore == safe.map { it.text }) ActionOutcome.ReadUnchanged else ActionOutcome.ReadChanged, null)
    }

    /**
     * The read after an action: effects (no change, rate-limit message, another app, an app pulled
     * back from the user's screen), then only the differences from the read the model last saw,
     * unless the page changed.
     */
    private suspend fun after(call: CallContext, t: ScreenTarget, before: Frame?, done: String, watch: AgentScreen.Watch? = null, forceEffective: Boolean = false): ToolResult {
        settle()
        val spill = agent.pullBack(call.sessionId, watch)
        if (t.agent && agent.showsProtected(t.displayId)) return protectedScreen(call, t, "screen")
        val v = view(call, t.displayId)
        val r = read(call, t.displayId, fresh = true)
        if (r == null) {
            // No structural backend returned a tree on this screen right now. Use its recognized
            // text as the only available effect measure instead of claiming "effect unknown"
            // without looking.
            if (t.agent && agent.showsProtected(t.displayId)) return protectedScreen(call, t, "screen")
            val bmp = screenshot(t)
            if (bmp != null && ScreenAccess.isBlank(bmp)) return protectedScreen(call, t, "screen")
            val lines = bmp?.let { runCatching { ocr.read(it) }.getOrNull() }
            if (bmp != null && lines != null) {
                val st = settings.current()
                val pkg = packageOf(t.displayId)
                when (ScreenFocus.check(pkg, v.lastPackage, context.packageName)) {
                    ScreenFocus.Verdict.SELF_WINDOW -> return ToolResult.error("self_window",
                        "DSH's own panel came to the front; nothing was acted on. Call screen_read again.")
                    ScreenFocus.Verdict.CHANGED -> return ToolResult.error("screen_changed",
                        "The screen changed to $pkg since the last read (${v.lastPackage}); stop and call screen_read before acting again.")
                    ScreenFocus.Verdict.OK -> Unit
                }
                val safe = ScreenPrivacy.redactLines(lines,
                    ScreenPrivacy.effectivePatterns(st.screenRedactionPatterns, st.screenRedactionByApp, pkg))
                val beforeText = v.ocr.map { it.text }
                val lastPkg = v.lastPackage
                if (pkg != null) v.lastPackage = pkg
                storeOcr(v, bmp, safe)
                val afterText = safe.map { it.text }
                val noEffect = beforeText.isNotEmpty() && beforeText == afterText
                val effects = buildList {
                    if (noEffect) add("Effect: nothing changed on screen.")
                    if (lastPkg != null && pkg != null && lastPkg != pkg)
                        add("Effect: switched to ${agent.label(pkg)} ($pkg).")
                    spill?.let(::add)
                }
                val screenText = if (safe.isEmpty()) "(no text recognized; no structural read)"
                    else "-- text recognized from the screenshot (tap with node \"t<n>\") --\n" + ScreenOcr.render(safe)
                return ToolResult.text((listOf(done) + effects + screenText).joinToString("\n"))
                    .withOutcome(if (noEffect) ActionOutcome.NoEffect else if (beforeText.isEmpty()) null else ActionOutcome.Effective, null)
            }
            clearOcr(v)
            val why = screenAccess.lastError ?: "no accessibility service or shell structure read is available"
            return ToolResult.text(done + "\nEffect: could not be read back ($why). Verify the screen before retrying.")
        }
        // A custom-drawn screen has (almost) no tree: whether it changed is judged by its recognized text.
        val sparse = r.frame.readableCount < ScreenOcr.SPARSE
        val textBefore = v.ocr.map { it.text }
        val shown = v.shown
        // Diffs leave out the status bar and shade: when the shade opened or closed, the full read shows it.
        val shade = before != null && before.systemUiChanged(r.frame)
        val screen = if (shown != null && !sparse && !shade) {
            val diff = ScreenDiff.of(shown, r.frame)
            if (diff.pageChanged) null
            else {
                val g = ++v.reads
                v.shown = r.frame
                val stale = if (v.ocr.isNotEmpty()) "\nText ids (t…) from earlier reads are no longer valid; use screen_read with ocr: true for new ones." else ""
                v.ocr = emptyList()
                (if (diff.empty) "Screen unchanged since read #${g - 1} (read #$g)."
                else "Screen now (read #$g) — changes since read #${g - 1}; everything else is unchanged:\n" + diff.render(shown, r.frame).trimEnd()) +
                    stale + visit(call, t, r.frame)
            }
        } else null
        val screenText = screen ?: "Screen now — ${full(call, t, r, 6000, forceOcr = false)}"
        val noEffect = Frame.noEffectOf(before, r.frame, shade, spill != null, sparse, textBefore, v.ocr.map { it.text }, forceEffective)
        val effects = buildList {
            if (noEffect) add("Effect: nothing changed on screen.")
            LimitNotice.find(before, r.frame)?.let {
                add("Effect: the app says \"$it\" — it is limiting these actions. Stop repeating them and tell the user.")
            }
            if (before != null && r.frame.packageName != before.packageName && r.frame.packageName != null)
                add("Effect: switched to ${agent.label(r.frame.packageName)} (${r.frame.packageName}).")
            spill?.let(::add)
        }
        return ToolResult.text((listOf(done) + effects + screenText).joinToString("\n"))
            .withOutcome(if (noEffect) ActionOutcome.NoEffect else ActionOutcome.Effective, r.frame.fingerprint)
    }

    private companion object {
        const val ERROR_INTERVAL_TOO_SHORT = 3 // AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
        const val ERROR_SECURE_WINDOW = 6 /* AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW (API 34) */
        const val KINDS = "login, captcha, payment, secure_page, choose, other"
        fun screenshotError(code: Int?) = when (code) {
            null -> "screenshots need Android 11+"
            1 -> "internal error"; 2 -> "accessibility screenshots are not enabled for DSH (re-enable the DSH accessibility service)"
            ERROR_INTERVAL_TOO_SHORT -> "called too often; wait a second"
            4 -> "invalid display"; 5 -> "invalid window"
            else -> "error code $code"
        }

    }

    /** A protected (FLAG_SECURE) page cannot be seen, so it is not operated blind: it goes to the user. */
    private suspend fun protectedScreen(call: CallContext, t: ScreenTarget, toolName: String): ToolResult {
        clearOcr(view(call, t.displayId))
        val pkg = packageOf(t.displayId) ?: DshAccessibilityService.instance?.snapshot(t.displayId)?.packageName ?: "this app"
        return takeover(call, t, toolName, "${agent.label(pkg)} 的当前页面禁止截图（支付、密码等安全页面），需要你在手机上完成这一步。", "secure_page",
            "The screen of $pkg is protected (screenshots are blocked)")
    }

    /**
     * Hands a step to the user (§2): card 我来处理 / 跳过; 我来处理 moves the agent screen's top task to
     * the user's screen (a step on the user's screen [t] is already in front of them); then 处理好了
     * (moved back, read again) / 我自己做完了 / 不做了. The agent screen is kept while the card waits;
     * a card that times out leaves the app with the user.
     */
    private suspend fun takeover(call: CallContext, t: ScreenTarget, toolName: String, reason: String, kind: String, why: String = "This step needs the user"): ToolResult {
        val sid = call.sessionId
        if (call.unattended || sid.isEmpty()) return ToolResult.error("needs_user",
            "$why ($reason). Automations cannot hand steps to the user; stop and report this.")
        val answer = agent.holding(sid) {
            try {
                call.waitFor("handle it on the phone") {
                    sessions.get().requestTakeover(sid, toolName, reason, kind) { t.agent && agent.handToUser(sid) != null }
                }
            } catch (e: CancellationException) {
                agent.leaveWithUser(sid)
                throw e
            }
        }
        // The key moment of the run for the user (§5): what they were asked, on which app, how it went.
        val app = runCatching { DshAccessibilityService.instance?.snapshot(t.displayId)?.packageName }.getOrNull()?.let(agent::label)
        val card = Card.Screen(context.getString(R.string.card_takeover, reason, context.getString(when (answer) {
            TakeoverAnswer.Handled -> R.string.card_takeover_handled; TakeoverAnswer.DoneByUser -> R.string.card_takeover_done
            TakeoverAnswer.Abort -> R.string.card_takeover_declined; else -> R.string.card_takeover_skipped
        })), app)
        return when (answer) {
            TakeoverAnswer.Skip, TakeoverAnswer.Start -> ToolResult.text("$why; the user skipped it (did not do it). Continue without it if you can; otherwise stop and summarize.")
            TakeoverAnswer.Abort -> { agent.leaveWithUser(sid); ToolResult.error("user_declined", "$why; the user chose not to do it. End this step and summarize.") }
            TakeoverAnswer.DoneByUser -> { agent.leaveWithUser(sid); ToolResult.text("$why; the user finished the task themselves on their screen. " +
                "Do not operate any more: only read the screen (screen: \"main\") to verify, then report.") }
            TakeoverAnswer.Handled -> {
                val back = agent.takeBack(sid)
                val now = agent.target(sid, if (t.agent) null else "main")
                settle()
                val screen = read(call, now.displayId, fresh = true)?.let {
                    "\nScreen now — ${full(call, now, it, 6000, forceOcr = false)}"
                } ?: ""
                ToolResult.text("$why; the user handled it and tapped 处理好了." + (if (back) " The app is back on the agent screen." else "") +
                    " Continue from the screen below; do not ask them to repeat it.$screen")
            }
        }.withCard(card)
    }

    private suspend fun shellKey(code: Int, d: Int): Boolean =
        controlMode().shellScreen && deviceShell.available() &&
            deviceShell.execArgv(listOf("input", "-d", d.toString(), "keyevent", code.toString())).code == 0

    /** One tap/long-press through the shell (Shizuku/ADB) when available, else the accessibility gesture. */
    private suspend fun tapAt(x: Float, y: Float, long: Boolean, d: Int): Boolean {
        val mode = controlMode()
        if (mode.shellScreen && deviceShell.available()) {
            val argv = if (long)
                listOf("input", "-d", d.toString(), "swipe", x.toInt().toString(), y.toInt().toString(), x.toInt().toString(), y.toInt().toString(), "700")
            else listOf("input", "-d", d.toString(), "tap", x.toInt().toString(), y.toInt().toString())
            if (deviceShell.execArgv(argv).code == 0) return true
        }
        if (!mode.a11yScreen) return false
        val a11y = DshAccessibilityService.instance
        return a11y != null && a11y.tap(x, y, if (long) 700 else 60, d)
    }

    /** D-2: runs a shell `input swipe` and maps its result; without accessibility there is no effect to diff. */
    private suspend fun shellSwipe(d: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long, kind: String, successText: String): ToolResult =
        SwipeFallback.result(kind, successText, deviceShell.execArgv(SwipeFallback.argv(d, x1, y1, x2, y2, durationMs)))

    /** An element (or recognized text line) the model referred to by id or text. */
    private class Hit(val node: AccessibilityNodeInfo?, val x: Int, val y: Int, val label: String?, val note: String? = null)

    /** Resolves `node` (e…, t…, or a bare number) / `text` against the fresh read [r]. Null when neither was given. */
    private fun locate(call: CallContext, d: Int, args: JsonObject, r: Read): Hit? {
        args.str("node")?.takeIf { it.isNotBlank() }?.let { raw ->
            val id = StableIds.normalize(raw)
            val v = view(call, d)
            if (id.startsWith("t")) {
                val line = id.drop(1).toIntOrNull()?.let { v.ocr.getOrNull(it - 1) }
                    ?: throw InvalidArgsException("Unknown text id $raw; call screen_read again (text ids come from text recognition)")
                return Hit(null, line.x, line.y, line.text)
            }
            return when (val l = v.ids.resolve(id, r.frame)) {
                is StableIds.Lookup.Found -> hit(r, l.index, null)
                is StableIds.Lookup.Relocated -> hit(r, l.index, "$id was gone; used the matching element now listed as ${l.newId}.")
                StableIds.Lookup.Gone -> throw InvalidArgsException("Element $id is no longer on screen (it changed or disappeared); call screen_read and use a current id.")
                StableIds.Lookup.Unknown -> throw InvalidArgsException("Unknown element id $raw; call screen_read first.")
            }
        }
        val text = args.str("text")?.takeIf { it.isNotBlank() } ?: return null
        val els = r.frame.elements
        val i = els.indexOfFirst { it.text == text || it.desc == text }.takeIf { it >= 0 }
            ?: els.indexOfFirst { (it.label ?: "").contains(text, ignoreCase = true) }.takeIf { it >= 0 }
        if (i != null) return hit(r, i, null)
        val line = view(call, d).ocr.firstOrNull { it.text.contains(text, ignoreCase = true) }
            ?: throw InvalidArgsException("No element with text '$text'; call screen_read")
        return Hit(null, line.x, line.y, line.text)
    }

    private fun hit(r: Read, i: Int, note: String?): Hit {
        val e = r.frame.elements[i]
        return Hit(r.snap.nodes.getOrNull(i), e.x, e.y, e.label, note)
    }

    /** The labelled element nearest to a coordinate tap (for pacing), within 80 px. */
    private fun labelAt(r: Read, x: Int, y: Int): String? = r.frame.elements.filter { it.label != null }
        .minByOrNull { hypot((it.x - x).toDouble(), (it.y - y).toDouble()) }
        ?.takeIf { hypot((it.x - x).toDouble(), (it.y - y).toDouble()) <= 80 }?.label

    /** A tap that reaches other people: an outward label on something tappable (a plain text label is not). */
    private fun outward(hit: Hit) = OutwardAction.matches(hit.label) && (hit.node == null || clickable(hit.node) != null)

    /**
     * Outward actions (send, post, follow…) in one app are spaced like a person would (§5). Waits
     * before the tap and returns the model-facing note, or null.
     */
    private suspend fun pace(call: CallContext, pkg: String?, hit: Hit): String? {
        if (pkg == null || !outward(hit)) return null
        val budget = call.deadlineMs - SystemClock.elapsedRealtime() - 15_000
        val wait = guard.pacing.waitBefore(pkg, SystemClock.elapsedRealtime()).coerceAtMost(budget.coerceAtLeast(0))
        if (wait < 1_000) return null
        delay(wait)
        return "Waited ${wait / 1000} s before this tap so the app does not take it for automation."
    }

    /** Every screen tool takes `screen`; acting on the agent screen stops while the user has taken it over. */
    private abstract inner class ScreenTool(name: String, risk: Risk, needsUnlock: Boolean, description: String, schema: SchemaBuilder.() -> Unit) :
        Tool(name, ToolGroup.Screen, risk, needsUnlock, description, {
            schema()
            screen()
        }, channel = ToolChannel.SCREEN) {
        abstract suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult

        override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult {
            val t = agent.target(call.sessionId, args.str("screen"))
            t.off?.let { return ToolResult.error("agent_display_off", it) }
            if (t.agent && risk != Risk.read && agent.userTookOver(call.sessionId)) return ToolResult.error("user_took_over",
                "The user took the app over from the agent screen and is using it on their own screen. Do not operate it; wait for their message or ask them.")
            // An explicitly selected channel never falls back to another channel: report it as
            // unavailable (the user can switch or set it up); Auto keeps the priority chain.
            screenAccess.channelError()?.let { return ToolResult.error("channel_unavailable", it) }
            // A screen action must never take over while the user is composing in DSH (focus or an
            // unsent draft). Bounded by the call's own deadline; reads keep running.
            if (risk != Risk.read && t.displayId == Display.DEFAULT_DISPLAY) {
                val idle = call.waitFor("finish typing in the composer") {
                    io.github.jackwener.dsh.core.platform.DshUi.awaitInputIdle(call.deadlineMs - SystemClock.elapsedRealtime())
                }
                if (!idle) return ToolResult.error("waiting_for_user", "Still composing; nothing was done.")
            }
            // The approval / quick panel is an Activity: if it is still in front, it owns the next tap.
            // Get DSH out of the way before resolving the target app; the user's screen underneath is
            // the only screen this call may read or act on.
            if (t.displayId == Display.DEFAULT_DISPLAY) screenAccess.hideSelf()
            val privacy = settings.current()
            val pkg = foreground(t)
            if (t.displayId == Display.DEFAULT_DISPLAY &&
                ScreenFocus.check(pkg, null, context.packageName) == ScreenFocus.Verdict.SELF_WINDOW) {
                return ToolResult.error("self_window",
                    "DSH's own approval or quick panel is still in front of the target app, so nothing was read or tapped. Close it or wait a moment, then call screen_read again.")
            }
            ScreenPrivacy.firstBlocked(args, pkg, privacy.screenBlocked)?.let { blocked ->
                return ToolResult.error("screen_blocked",
                    "The user's screen privacy policy blocks reading or operating '$blocked'. Ask the user to handle this app themselves, or use another app.")
            }
            val r = run(args, call, t)
            val result = t.note?.let { r.prependText(it) } ?: r
            return ScreenPrivacy.redactResult(result, ScreenPrivacy.effectivePatterns(privacy.screenRedactionPatterns, privacy.screenRedactionByApp, pkg))
        }
    }

    override val tools = listOf(
        object : ScreenTool("screen_read", Risk.read, true,
            "Read what is on screen as a list of UI elements: [e12] Type \"text\" #resource-id {flags} @x,y (center, in screen pixels). " +
                "Ids stay the same across reads while the element is unchanged; use them with screen_tap/screen_type/screen_scroll. " +
                "When the tree has little text (custom-drawn apps, games) recognized text lines [t1]… are added, tappable the same way. " +
                "{wheel} marks a picker wheel: set it with screen_set_wheel. Prefer this over screenshots.", {
                bool("ocr", "Also recognize text in a screenshot (when elements are missing from the list)")
            }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                if (t.agent && agent.showsProtected(t.displayId)) return protectedScreen(call, t, name)
                val r = read(call, t.displayId, fresh = true) ?: return ocrRead(call, t)
                if (r.frame.packageName == context.packageName) return ToolResult.error("self_window",
                    "DSH's own panel was still the foreground window, so the screen was not returned. Call screen_read again after it hides.")
                val v = view(call, t.displayId)
                val same = v.shown?.fingerprint == r.frame.fingerprint
                val textBefore = v.ocr.map { it.text }
                val text = full(call, t, r, 12000, forceOcr = args.bool("ocr") == true)
                val unchanged = same && textBefore == v.ocr.map { it.text }
                return ToolResult.text(text).withOutcome(if (unchanged) ActionOutcome.ReadUnchanged else ActionOutcome.ReadChanged, r.frame.fingerprint)
            }
        },
        object : ScreenTool("screen_capture", Risk.read, true,
            "Screenshot of the screen as an image. Use only when screen_read is not enough (images, canvas, games). " +
                "The image is downscaled; the caption gives the factor to convert image pixels to the screen pixels that screen_tap/screen_swipe take.", {}) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val d = t.displayId
                val mode = controlMode()
                if (t.agent && agent.showsProtected(d)) return protectedScreen(call, t, name)
                val captured = screenAccess.capture(t)
                if (captured.errorCode == ERROR_SECURE_WINDOW) return protectedScreen(call, t, name)
                val bmp = captured.bitmap ?: return ToolResult.error("screen_capture_unavailable",
                    if (mode == ControlMode.Auto) "Screenshot failed: no screenshot channel worked. Enable accessibility or Shizuku/ADB."
                    else "Screenshot failed on the selected ${mode.id} channel. Set it up or switch the control channel in Settings → Phone control.")
                val interactive = context.getSystemService(PowerManager::class.java).isInteractive
                if ((t.agent || interactive) && ScreenAccess.isBlank(bmp)) return protectedScreen(call, t, name)
                val st = settings.current()
                val privacyPatterns = ScreenPrivacy.effectivePatterns(st.screenRedactionPatterns, st.screenRedactionByApp, packageOf(d))
                val safe = ocr.redact(bmp, privacyPatterns)
                    ?: return ToolResult.error("screen_redaction_failed",
                        "Screenshot privacy check could not be completed (text recognition failed or a protected secret field was seen); nothing was captured.")
                val img = Images.encode(safe)
                val k = safe.width.toFloat() / img.width
                val caption = (if (img.width == safe.width) "image ${img.width}x${img.height} = screen pixels"
                    else "image ${img.width}x${img.height} = screen ${safe.width}x${safe.height} scaled ${"%.3f".format(1 / k)}. " +
                        "screen_tap/screen_swipe take SCREEN pixels: multiply image coordinates by ${"%.3f".format(k)}.") + " (${where(t)})"
                return ToolResult.image(Images.MIME, Base64.encodeToString(img.bytes, Base64.NO_WRAP), caption)
            }
        },
        object : ScreenTool("screen_tap", Risk.write, true,
            "Tap an element (id from the latest screen read: e12, or a recognized text line: t3), visible text, or screen-pixel coordinates. " +
                "Returns the effect and what changed on screen.", {
                string("node", "Element id from the latest screen read (e12) or recognized text id (t3)")
                string("text", "Visible text/description of the element to tap")
                number("x", "X in screen pixels"); number("y", "Y in screen pixels")
                string("kind", "Tap kind", enum = listOf("tap", "long"))
            }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val d = t.displayId
                val long = args.str("kind") == "long"
                val px = args.int("x"); val py = args.int("y")
                // Capture the frame the model/user chose from before the fresh execution read.
                val approved = view(call, d).ids.latest
                val requestedNode = args.str("node")?.takeIf { it.startsWith("e") }
                val watch = if (t.agent) agent.watch(call.sessionId) else null
                val r0 = read(call, d, fresh = true)
                // No structural read (no accessibility and no shell uiautomator): coordinates and OCR
                // text ids still work through Shizuku/ADB alone, and the screenshot readback measures
                // the effect when one is available.
                if (r0 == null) {
                    val v = view(call, d)
                    val expected = v.lastPackage
                    val pkg = packageOf(d)
                    if (t.agent && agent.showsProtected(d)) return protectedScreen(call, t, name)
                    when (ScreenFocus.check(pkg, expected, context.packageName)) {
                        ScreenFocus.Verdict.SELF_WINDOW -> return ToolResult.error("self_window",
                            "DSH's own approval or quick panel is in front; nothing was tapped. Call screen_read again after it hides.")
                        ScreenFocus.Verdict.CHANGED -> return ToolResult.error("screen_changed",
                            "The screen changed since the last read: expected $expected, now $pkg. Call screen_read and choose the target again; nothing was tapped.")
                        ScreenFocus.Verdict.OK -> Unit
                    }
                    if (!coordinateGate.admit(SystemClock.elapsedRealtime())) return ToolResult.error("coordinate_rate_limit",
                        "Too many coordinate/OCR taps without a structural read; call screen_read or use element ids first. Nothing was tapped.")
                    var fresh = screenshot(t)
                    if (fresh != null && ScreenAccess.isBlank(fresh)) return protectedScreen(call, t, name)
                    val node = args.str("node")
                    val text = args.str("text")
                    val target: Pair<Int, OcrLine>? = when {
                        node != null && node.startsWith("t") -> {
                            val idx = node.drop(1).toIntOrNull()
                            val line = idx?.let { v.ocr.getOrNull(it - 1) }
                                ?: throw InvalidArgsException("Unknown text id $node; call screen_read again for current t<n> ids")
                            idx to line
                        }
                        text != null -> v.ocr.withIndex().firstOrNull { it.value.text.contains(text, ignoreCase = true) }
                            ?.let { (i, l) -> (i + 1) to l }
                        else -> null
                    }
                    if (target != null) {
                        val (idx, line) = target
                        val hit = Hit(null, line.x, line.y, line.text)
                        // The target neighbourhood must still be the one the model saw; a status-bar
                        // tick elsewhere does not invalidate it, but a redrawn button does.
                        if (fresh != null && ScreenSpot.changed(v.ocrSpots[idx], ocr.spotKey(fresh, line.x, line.y)))
                            return ToolResult.error("screen_changed",
                                "The text target [t$idx] moved or changed since the last read; call screen_read and choose it again; nothing was tapped.")
                        val paced = pace(call, pkg, hit)
                        if (paced != null) {
                            fresh = screenshot(t)
                            if (fresh != null && ScreenAccess.isBlank(fresh)) return protectedScreen(call, t, name)
                            if (ScreenFocus.check(packageOf(d), expected, context.packageName) != ScreenFocus.Verdict.OK ||
                                fresh != null && ScreenSpot.changed(v.ocrSpots[idx], ocr.spotKey(fresh, line.x, line.y)))
                                return ToolResult.error("screen_changed",
                                    "The screen changed while waiting; call screen_read and choose the target again; nothing was tapped.")
                        }
                        val tapped = tapAt(line.x.toFloat(), line.y.toFloat(), long, d)
                        if (tapped && outward(hit)) pkg?.let { guard.pacing.noteDone(it, SystemClock.elapsedRealtime()) }
                        val done = if (tapped) "Tapped at ${line.x},${line.y} (OCR target [t$idx])" else "Tap was cancelled"
                        return after(call, t, null, listOfNotNull(paced, done).joinToString("\n"), watch)
                    }
                    if (px != null && py != null) {
                        val done = if (tapAt(px.toFloat(), py.toFloat(), long, d)) "Tapped at $px,$py" else "Tap was cancelled"
                        return after(call, t, null, done, watch)
                    }
                    return ToolResult.error("accessibility_required",
                        "No accessibility or shell structure read is available; call screen_read first for OCR text ids, or pass x/y coordinates.")
                }
                val v = view(call, d)
                val expected = v.lastPackage
                // Execution-time re-verification: approval snapshot must equal the fresh target frame,
                // so a redraw between approval and execution aborts instead of tapping a different button.
                if (requestedNode != null && approved != null) {
                    val id = StableIds.normalize(requestedNode)
                    val idx = approved.indexOf(id)
                    val before = idx?.let { approved.elements.getOrNull(it) }
                    val after = idx?.let { r0.frame.elements.getOrNull(it) }
                    if (before == null || after == null ||
                        approved.packageName != r0.frame.packageName ||
                        approved.fingerprint != r0.frame.fingerprint ||
                        r0.frame.indexOf(id) != idx ||
                        before.identity != after.identity
                    ) return ToolResult.error("screen_changed",
                        "The target [$requestedNode] or its screen changed since approval; nothing was tapped. Call screen_read and choose it again.")
                }
                // The screen read the model chose the target from is the contract. If another app came
                // to the front while the approval was pending, a tap would land on something the user
                // and the model never selected: fail closed and make the model read again.
                when (ScreenFocus.check(r0.frame.packageName, expected, context.packageName)) {
                    ScreenFocus.Verdict.SELF_WINDOW -> return ToolResult.error("self_window",
                        "The screen read is DSH's own panel, not the target app; nothing was tapped. Call screen_read again after the panel hides.")
                    ScreenFocus.Verdict.CHANGED -> return ToolResult.error("screen_changed",
                        "The screen changed since the last read: expected $expected, now ${r0.frame.packageName}. " +
                            "Call screen_read and choose the target again; nothing was tapped.")
                    ScreenFocus.Verdict.OK -> Unit
                }
                fun target(r: Read) = locate(call, d, args, r) ?: run {
                    val x = px ?: throw InvalidArgsException("Give node, text, or x/y")
                    val y = py ?: throw InvalidArgsException("missing y")
                    Hit(null, x, y, labelAt(r, x, y))
                }
                var r = r0
                var hit = target(r)
                // The wait can be long: find the target again on the screen as it is after it.
                val paced = pace(call, r.frame.packageName, hit)
                if (paced != null) {
                    val again = read(call, d, fresh = true)
                        ?: return ToolResult.error("screen_unreadable", "The screen could not be read after waiting; nothing was tapped. Call screen_read and retry.")
                    when (ScreenFocus.check(again.frame.packageName, expected, context.packageName)) {
                        ScreenFocus.Verdict.SELF_WINDOW -> return ToolResult.error("self_window",
                            "DSH's own panel came to the front while waiting; nothing was tapped. Call screen_read again.")
                        ScreenFocus.Verdict.CHANGED -> return ToolResult.error("screen_changed",
                            "The screen changed while waiting: expected $expected, now ${again.frame.packageName}. Call screen_read and choose the target again; nothing was tapped.")
                        ScreenFocus.Verdict.OK -> Unit
                    }
                    r = again
                    hit = target(r)
                }
                val c = hit.node?.takeIf { it.refresh() }?.let(::clickable)
                var tapped = true
                val done = if (c != null && !deviceShell.available() && c.performAction(if (long) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK)) {
                    "Tapped [${hit.label ?: "element"}]"
                } else {
                    val (x, y) = hit.node?.let { n -> Rect().also(n::getBoundsInScreen).let { it.centerX() to it.centerY() } } ?: (hit.x to hit.y)
                    tapped = tapAt(x.toFloat(), y.toFloat(), long, d)
                    if (tapped) "Tapped at $x,$y" + (hit.label?.let { " [$it]" } ?: "") else "Tap was cancelled"
                }
                if (tapped && outward(hit)) r.frame.packageName?.let { guard.pacing.noteDone(it, SystemClock.elapsedRealtime()) }
                return after(call, t, r.frame, listOfNotNull(paced, hit.note, done).joinToString("\n"), watch)
            }

        },
        object : ScreenTool("screen_type", Risk.write, true,
            "Type text into an editable field (element id, or the focused field). Replaces the field's content unless append=true. " +
                "submit=true then presses the keyboard's Enter/Search key. Works in WebView/Flutter fields too (falls back to the DSH keyboard, Shizuku or paste).", {
                string("text", "Text to enter", required = true)
                string("node", "Editable element id from the latest screen read (default: focused field)")
                bool("append", "Append instead of replacing")
                bool("submit", "Press Enter/Search afterwards (for search boxes without a button)")
            }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val d = t.displayId
                val mode = controlMode()
                if (!mode.a11yScreen || (mode == ControlMode.Auto && DshAccessibilityService.instance == null)) {
                    val text = args.reqStr("text")
                    val ascii = text.all { it.code in 0x20..0x7e }
                    if (!ascii && d != Display.DEFAULT_DISPLAY)
                        return ToolResult.error("accessibility_required",
                            "Typing non-ASCII text on the background screen needs the DSH accessibility service: " +
                                "switch the control channel to Accessibility or Auto in Settings → Phone control and enable DSH accessibility " +
                                "(the shell channel and input methods can only type ASCII here). Nothing was typed.")
                    if (!deviceShell.available())
                        return ToolResult.error("accessibility_required", "No accessibility service and no Shizuku/ADB shell to type.")
                    val append = args.bool("append") == true
                    val before = read(call, d, fresh = true)
                    if (before != null) {
                        when (ScreenFocus.check(before.frame.packageName, view(call, d).lastPackage, context.packageName)) {
                            ScreenFocus.Verdict.SELF_WINDOW -> return ToolResult.error("self_window",
                                "DSH's own panel is in front; nothing was typed. Call screen_read again.")
                            ScreenFocus.Verdict.CHANGED -> return ToolResult.error("screen_changed",
                                "The screen changed since the last read; call screen_read and choose the field again; nothing was typed.")
                            ScreenFocus.Verdict.OK -> Unit
                        }
                        // The shell structure identifies an editable field; tapping it makes the
                        // shell `input text` land in that field. Replacing a field that already has
                        // text needs select-all, which shell input cannot do reliably: say so
                        // instead of silently appending.
                        val hit = locate(call, d, args.only("node"), before)
                        val idx = when {
                            hit != null -> before.frame.elements.indexOfFirst { it.x == hit.x && it.y == hit.y }
                            else -> before.frame.elements.indexOfFirst { it.editable && "focused" in it.flags }
                        }
                        val element = before.frame.elements.getOrNull(idx)
                            ?: return ToolResult.error("no_focus", "No editable field was found in the shell UI hierarchy. Pass its id as node or tap the field first.")
                        if (!element.editable)
                            return ToolResult.error("invalid_args", "Element [${before.frame.ids[idx]}] is not an editable field.")
                        if (!tapAt(element.x.toFloat(), element.y.toFloat(), false, d))
                            return ToolResult.error("input_failed", "Could not tap the field to focus it; nothing was typed.")
                        delay(350)
                        val watch = if (t.agent) agent.watch(call.sessionId) else null
                        // `input text` is ASCII only and cannot replace existing content; those cases go
                        // through the DSH input method selected with the shell user (no accessibility).
                        val typed = textInput.typeShell(text, append, d)
                            ?: return ToolResult.error("input_failed",
                                "Neither shell input nor the DSH input method accepted the text; enable accessibility or tap the field and retry.")
                        val method = typed.method
                        val submitted = if (args.bool("submit") == true) {
                            if (shellKey(66, d)) " and pressed Enter (shell)" else " (submit requested, but Enter could not be sent; tap the submit button)"
                        } else ""
                        return after(call, t, before.frame, "Entered text ($method, field ${before.frame.ids[idx]})$submitted", watch)
                    }
                    // No structural read: type into the already focused field. Replacing/Unicode goes
                    // through the input method (main display only); plain appended ASCII can use input text.
                    // If even the shell structure read failed on this screen, plain ASCII can still
                    // go to the focused field through `input -d`; replacing existing text needs
                    // select-all and remains an accessibility action.
                    val typed = textInput.typeShell(text, append, d)
                        ?: return ToolResult.error("input_failed",
                            "Neither shell input nor the DSH input method accepted the text; enable accessibility or tap the field and retry.")
                    val replaceLost = !append && d != Display.DEFAULT_DISPLAY && ascii
                    val submitted = if (args.bool("submit") == true && !shellKey(66, d))
                        " (submit requested, but Enter could not be sent; tap the submit button)" else ""
                    val watch = if (t.agent) agent.watch(call.sessionId) else null
                    val note = if (replaceLost) " — the field was not cleared (replacing needs accessibility)" else ""
                    return after(call, t, null, "Entered text (${typed.method}$note; no structural read; verify on screen)$submitted", watch)
                }
                val r = read(call, d, fresh = true) ?: return ToolResult.error("screen_unreadable",
                    "The screen could not be read; nothing was typed. Call screen_read and retry.")
                val hit = locate(call, d, args.only("node"), r)
                val text = args.reqStr("text")
                val append = args.bool("append") == true
                val focused = if (hit == null) focusedInput(d, r) else null
                // Without a field id, typing goes to whatever holds input focus: with no focused field and no
                // keyboard showing, the text would go nowhere (or be pasted somewhere), so do not try.
                if (hit == null && focused?.isEditable != true && !svc().imeShown(d)) return ToolResult.error("no_focus",
                    "No input field has focus on this screen and no keyboard is showing, so nothing was typed. " +
                        "Tap the field first (screen_tap), or pass its id as node, then call screen_type again.")
                val target = hit?.node ?: focused
                // Capture before typing (the node may be recycled afterwards); a password field's
                // successful input must not be reported as NoEffect — see after(forceEffective).
                val passwordField = target?.isPassword == true
                val before = target?.takeUnless { it.isPassword }?.let { TextInput.shownText(it) }
                val out = textInput.type(svc(), target, text, append, d)
                    ?: return ToolResult.error("input_failed", if (target == null) "No focused input field; tap the field first, then call screen_type again."
                        else "The field did not accept text by any method (set text, keyboard, Shizuku, paste). Tap the field and retry, or ask the user to type it.")
                val watch = if (t.agent) agent.watch(call.sessionId) else null
                // Read back the field that received the text (the focused one when no field was known beforehand).
                val shown = out.fieldText ?: if (target == null) {
                    read(call, d, fresh = true)?.let { rr -> focusedInput(d, rr) }?.takeIf { it.isEditable && !it.isPassword }?.let { TextInput.shownText(it) }
                } else null
                val expected = if (append) (before.orEmpty() + text) else text
                val readBack = shown?.let { s ->
                    "; the field now shows: \"${s.take(300)}\"" + if (TextInput.differs(expected, s))
                        " — this differs from the requested text (the field may have rejected, reformatted or truncated it, or kept old text); check and correct it" else ""
                } ?: ""
                val submitted = if (args.bool("submit") == true) " and pressed " + (pressEnter(false, d, r) ?: "Enter (failed: no method worked)") else ""
                // out is non-null here: type() returns null on total failure and we returned above.
                return after(call, t, r.frame, listOfNotNull(hit?.note, "Entered text (${out.method})$submitted$readBack").joinToString("\n"), watch,
                    forceEffective = passwordField)
            }

            private fun focusedInput(d: Int, r: Read): AccessibilityNodeInfo? =
                if (d == Display.DEFAULT_DISPLAY) svc().findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                else r.snap.nodes.firstOrNull { it.isEditable && it.isFocused }
        },
        object : ScreenTool("screen_set_wheel", Risk.write, true,
            "Set a wheel picker to a value in one call (time/date/number spinners, NumberPicker, the scrolling columns in alarm, " +
                "train/flight booking and similar apps) instead of swiping it step by step. Give the wheel's id (marked {wheel} in screen_read) " +
                "or the id of the value it shows now (e12, or t3 for recognized text), and the value as the wheel writes it (\"07\", \"40\", \"下午\", \"2026年\"). " +
                "One column per call: for hour and minute call it twice. Uses the picker's text field, scroll actions or slow drags, reading the value back after each move. " +
                "Returns the value now shown (with the previous value, attempts and method), or wheel_at_end / wheel_unreadable / wheel_not_moving / wheel_not_reached with what it shows.", {
                string("node", "Id of the wheel or of the value it currently shows (e12 / t3)", required = true)
                string("value", "Target value as shown on the wheel", required = true)
            }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val d = t.displayId
                if (t.agent && agent.showsProtected(d)) return protectedScreen(call, t, name)
                val mode = controlMode()
                val a11y = DshAccessibilityService.instance.takeIf { mode.a11yScreen }
                val shell = mode.shellScreen && deviceShell.available()
                if (a11y == null && !shell) return ToolResult.error("accessibility_required",
                    "Setting a wheel picker needs accessibility or Shizuku/ADB (shell drags); neither is available.")
                val value = args.reqStr("value").trim().ifEmpty { throw InvalidArgsException("value is empty") }
                val r = read(call, d, fresh = true)
                val hit = if (r != null) {
                    locate(call, d, args.only("node"), r)
                } else {
                    // Without a structural read the only valid id is a recognised-text id from the
                    // last screen_read of this display; element ids cannot be resolved.
                    val raw = args.reqStr("node")
                    val id = StableIds.normalize(raw)
                    val idx = id.drop(1).toIntOrNull()?.takeIf { id.startsWith("t") }
                    val v = view(call, d)
                    val line = idx?.let { v.ocr.getOrNull(it - 1) }
                        ?: throw InvalidArgsException("Unknown text id $raw: call screen_read again for current t<n> ids")
                    val fresh = screenshot(t)
                    when (ScreenFocus.check(packageOf(d), v.lastPackage, context.packageName)) {
                        ScreenFocus.Verdict.SELF_WINDOW -> return ToolResult.error("self_window",
                            "DSH's own panel is in front; nothing was changed. Call screen_read again.")
                        ScreenFocus.Verdict.CHANGED -> return ToolResult.error("screen_changed",
                            "The screen changed since the last read; call screen_read and choose the wheel again.")
                        ScreenFocus.Verdict.OK -> Unit
                    }
                    if (fresh != null && ScreenAccess.isBlank(fresh)) return protectedScreen(call, t, name)
                    if (fresh != null && ScreenSpot.changed(v.ocrSpots[idx], ocr.spotKey(fresh, line.x, line.y)))
                        return ToolResult.error("screen_changed",
                            "The text target [t$idx] moved or changed since the last read; call screen_read and choose it again.")
                    Hit(null, line.x, line.y, line.text)
                } ?: throw InvalidArgsException("Give node: the id of the wheel or of the value it shows (call screen_read first)")
                val (x, y) = hit.node?.let { n -> Rect().also(n::getBoundsInScreen).let { it.centerX() to it.centerY() } } ?: (hit.x to hit.y)
                val m = metrics(d)
                val watch = if (t.agent) agent.watch(call.sessionId) else null
                val recognize: suspend () -> List<OcrLine>? = {
                    screenshot(t)?.takeUnless { ScreenAccess.isBlank(it) }?.let { b -> runCatching { ocr.read(b) }.getOrNull() }
                }
                val setter = if (a11y != null) {
                    WheelSetter(a11y, d, m.heightPixels, m.density, recognize = recognize)
                } else {
                    WheelSetter(
                        svc = null,
                        displayId = d,
                        screenHeight = m.heightPixels,
                        density = m.density,
                        elements = { screenAccess.structure(d, true).structure?.snap?.elements.orEmpty() },
                        onDrag = { drag, display ->
                            deviceShell.execArgv(SwipeFallback.argv(display, drag.x, drag.fromY, drag.x, drag.toY, drag.durationMs)).code == 0
                        },
                        recognize = recognize,
                    )
                }
                return when (val out = setter.set(hit.node, x, y, value)) {
                    is WheelSetter.Done -> after(call, t, r?.frame, listOfNotNull(hit.note,
                        "Wheel set: value \"${out.value}\" (from \"${out.from}\", ${out.attempts} attempts, method ${out.method})").joinToString("\n"), watch)
                    is WheelSetter.Failed -> ToolResult.error(out.code, listOfNotNull(hit.note, out.message).joinToString("\n"))
                }
            }
        },
        object : ScreenTool("screen_swipe", Risk.write, true, "Swipe/drag from (x1,y1) to (x2,y2), in screen pixels.", {
            number("x1", "Start X (screen pixels)", required = true); number("y1", "Start Y (screen pixels)", required = true)
            number("x2", "End X (screen pixels)", required = true); number("y2", "End Y (screen pixels)", required = true)
            int("durationMs", "Default 300")
        }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val d = t.displayId
                fun i(k: String) = args.int(k) ?: throw InvalidArgsException("missing $k")
                val x1 = i("x1"); val y1 = i("y1"); val x2 = i("x2"); val y2 = i("y2")
                val duration = (args.int("durationMs") ?: 300).toLong().coerceIn(50, 5000)
                // Shizuku/ADB is the execution channel; accessibility is only an optional effect observer.
                if (controlMode().shellScreen && deviceShell.available()) {
                    val before = read(call, d, fresh = true)
                    val watch = if (t.agent) agent.watch(call.sessionId) else null
                    val res = shellSwipe(d, x1, y1, x2, y2, duration, "swipe", "Swiped (shell input)")
                    return if (res.ok) after(call, t, before?.frame, "Swiped (shell input)", watch) else res
                }
                if (DshAccessibilityService.instance == null) return ToolResult.error("accessibility_required", "Swipe needs Shizuku/ADB or accessibility.")
                val before = read(call, d, fresh = true)?.frame
                    ?: return ToolResult.error("screen_unreadable", "The screen could not be read; nothing was swiped.")
                svc().swipe(x1.toFloat(), y1.toFloat(), x2.toFloat(), y2.toFloat(), duration, d)
                return after(call, t, before, "Swiped")
            }
        },
        object : ScreenTool("screen_scroll", Risk.write, true, "Scroll the screen or a scrollable element.", {
            string("direction", "Direction", required = true, enum = listOf("down", "up", "left", "right"))
            string("node", "Scrollable element id (optional)")
        }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val d = t.displayId
                val dir = SwipeFallback.validDirection(args.str("direction"))
                val m = metrics(d)
                // D-2: without an accessibility tree there is no node to scroll and no effect to diff —
                // judge the scroll by screen coordinates through the shell alone.
                if (controlMode().shellScreen && deviceShell.available() &&
                    (args.str("node") == null || !controlMode().a11yScreen || DshAccessibilityService.instance == null)) {
                    val p = SwipeFallback.scrollPoints(dir, m.widthPixels, m.heightPixels)
                    val before = read(call, d, fresh = true)
                    val watch = if (t.agent) agent.watch(call.sessionId) else null
                    val res = shellSwipe(d, p[0], p[1], p[2], p[3], 350, "scroll", "Scrolled $dir (shell input)")
                    return if (res.ok) after(call, t, before?.frame, "Scrolled $dir (shell input)", watch) else res
                }
                if (DshAccessibilityService.instance == null) return ToolResult.error("accessibility_required", "Scrolling an element needs accessibility or a shell coordinate scroll.")
                val r = read(call, d, fresh = true) ?: return ToolResult.error("screen_unreadable", "The screen could not be read; nothing was scrolled.")
                val n = locate(call, d, args.only("node"), r)?.node
                if (n != null && n.isScrollable) {
                    n.performAction(if (dir == "down" || dir == "right") AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
                } else {
                    val p = SwipeFallback.scrollPoints(dir, m.widthPixels, m.heightPixels)
                    svc().swipe(p[0].toFloat(), p[1].toFloat(), p[2].toFloat(), p[3].toFloat(), 350, d)
                }
                return after(call, t, r.frame, "Scrolled $dir")
            }
        },
        object : ScreenTool("screen_key", Risk.write, true,
            "Press a key. enter/search = the keyboard's action key in the focused field (submit a search box or a form); delete = backspace; " +
                "back/home/recents; notifications/quick_settings open the shade; lock_screen turns the screen off. " +
                "On the agent screen only enter/search/delete/back/home apply.", {
            string("key", "Key", required = true, enum = listOf("enter", "search", "delete", "back", "home", "recents", "notifications", "quick_settings", "lock_screen"))
        }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val key = args.reqStr("key")
                val d = t.displayId
                // D-2 sibling: read() may have no structural tree here. Without it, do not fail
                // before the shell fallbacks below; the effect cannot be diffed, same as swipe/scroll.
                val a11y = DshAccessibilityService.instance.takeIf { controlMode().a11yScreen }
                val r = read(call, d, fresh = true)
                val done: String = when (key) {
                    "enter", "search" -> pressEnter(key == "search", d, r) ?: return ToolResult.error("failed",
                        "Could not press $key: the focused field takes no editor action and shell access (Shizuku or ADB) is not available. Tap the on-screen search/send button instead (screen_read to find it).")
                    "delete" -> when {
                        shellKey(67, d) -> "Pressed delete (shell)"
                        d == Display.DEFAULT_DISPLAY && a11y != null && a11y.deleteBackward() -> "Deleted one character"
                        else -> return ToolResult.error("failed", "No focused text field to delete from.")
                    }
                    else -> {
                        val global = when (key) {
                            "back" -> GLOBAL_ACTION_BACK; "home" -> GLOBAL_ACTION_HOME; "recents" -> GLOBAL_ACTION_RECENTS
                            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS; "lock_screen" -> GLOBAL_ACTION_LOCK_SCREEN
                            else -> GLOBAL_ACTION_NOTIFICATIONS
                        }
                        if (key in setOf("back", "home") && shellKey(if (key == "back") 4 else 3, d)) {
                            "Pressed $key"
                        } else if (d != Display.DEFAULT_DISPLAY) {
                            val code = when (key) { "back" -> 4; "home" -> 3; else -> throw InvalidArgsException("'$key' only works on the user's screen (screen: \"main\")") }
                            if (!shellKey(code, d)) return ToolResult.error("shizuku_unavailable", "Keys on the agent screen need Shizuku.")
                            "Pressed $key"
                        } else if (a11y == null) {
                            // No tree-based global action without accessibility; only back/home have
                            // shell keyevent equivalents. Shade/lock actions stay a11y-only by design.
                            val code = when (key) { "back" -> 4; "home" -> 3; else ->
                                return ToolResult.error("accessibility_required", "'$key' needs the accessibility service; shell input has no equivalent.")
                            }
                            if (!shellKey(code, d)) return ToolResult.error("shizuku_unavailable", "Keys without accessibility need Shizuku or ADB.")
                            "Pressed $key"
                        } else if (a11y.performGlobalAction(global)) "Pressed $key" else return ToolResult.error("failed", "Android refused '$key'.")
                    }
                }
                if (key == "lock_screen") return ToolResult.text(done)
                val watch = if (t.agent) agent.watch(call.sessionId) else null
                return after(call, t, r?.frame, done, watch)
            }
        },
        object : ScreenTool("screen_wait", Risk.read, true,
            "Wait until an element with this text appears (or disappears with gone=true), or until an app is in front, instead of sleeping and polling. " +
                "Returns the screen when the condition holds or after the timeout.", {
                string("text", "Visible text/description to wait for")
                string("package", "Wait until this app is in front")
                bool("gone", "Wait for the text to disappear instead")
                int("timeoutMs", "Default 10000, max 30000")
            }) {
            override suspend fun run(args: JsonObject, call: CallContext, t: ScreenTarget): ToolResult {
                val text = args.str("text"); val pkg = args.str("package")
                if (text == null && pkg == null) throw InvalidArgsException("Give text and/or package")
                val gone = args.bool("gone") == true
                val until = SystemClock.elapsedRealtime() + (args.int("timeoutMs") ?: 10_000).coerceIn(500, 30_000)
                while (true) {
                    val r = read(call, t.displayId, fresh = true)
                    val v = view(call, t.displayId)
                    var pkgNow: String? = r?.frame?.packageName
                    val hasText: Boolean
                    if (r != null) {
                        hasText = text == null || r.frame.elements.any { e -> (e.text ?: "").contains(text, true) || (e.desc ?: "").contains(text, true) }
                    } else {
                        // OCR is the only channel for this screen (typically the agent screen
                        // without accessibility); a screenshot failure means the condition is
                        // unobservable, not false.
                        val bmp = screenshot(t)
                        val blank = bmp?.let(ScreenAccess::isBlank) == true
                        val lines = bmp?.takeIf { !blank }?.let { runCatching { ocr.read(it) }.getOrNull() }
                        val st = settings.current()
                        val p = packageOf(t.displayId)
                        if (p != null) pkgNow = p
                        if (bmp != null && lines != null) {
                            val safe = ScreenPrivacy.redactLines(lines,
                                ScreenPrivacy.effectivePatterns(st.screenRedactionPatterns, st.screenRedactionByApp, p))
                            storeOcr(v, bmp, safe)
                            hasText = text == null || safe.any { it.text.contains(text, true) }
                        } else {
                            clearOcr(v)
                            if (text != null) {
                                // No observation of the text condition: never claim "Condition met"
                                // (or "gone") from a failed/blank screenshot.
                                return ToolResult.error("screen_unreadable",
                                    "The screen could not be read to check '$text'" +
                                        (screenAccess.lastError?.let { " ($it)" } ?: "") +
                                        (if (blank) " (the page is protected)" else "") +
                                        "; enable accessibility or fix the screenshot channel, then retry.")
                            }
                            hasText = true
                        }
                    }
                    val ok = (pkg == null || pkgNow == pkg) && (if (gone && text != null) !hasText else hasText)
                    if (ok || SystemClock.elapsedRealtime() > until) {
                        if (r != null) {
                            return ToolResult.text("${if (ok) "Condition met" else "Timed out waiting"} — ${full(call, t, r, 6000, forceOcr = false)}")
                                .withOutcome(null, r.frame.fingerprint)
                        }
                        val ocrText = if (v.ocr.isEmpty()) "(no text recognized; no structural read)"
                            else "-- text recognized from the screenshot --\n" + ScreenOcr.render(v.ocr)
                        return ToolResult.text("${if (ok) "Condition met" else "Timed out waiting"} — no structural read available\n$ocrText")
                            .withOutcome(null, null)
                    }
                    delay(500)
                }
            }
        },
        object : Tool("hand_to_user", ToolGroup.Screen, Risk.read, false,
            "Hand the current step to the user when only they can or should do it: signing in, a captcha, a payment, a protected page, " +
                "or a choice that is theirs to make. The user sees a card with the reason; the app moves to their screen while they handle it " +
                "and comes back afterwards. Returns whether they handled it (then the screen is read again), finished the task themselves, skipped or stopped.", {
                string("reason", "What the user should do, in the user's language (shown to them), e.g. \"请登录你的淘宝账号\"", required = true)
                string("kind", "Kind of step", required = true, enum = KINDS.split(", "))
                screen()
            }, timeoutMs = ToolDescriptor.UNLOCK_TIMEOUT_MS, channel = ToolChannel.SCREEN) {
            override suspend fun invoke(args: JsonObject, call: CallContext): ToolResult =
                takeover(call, agent.target(call.sessionId, args.str("screen")), name, args.reqStr("reason"), args.str("kind") ?: "other")
        },
    )

    private fun JsonObject.only(vararg keys: String) = JsonObject(filter { it.key in keys })

    /** Foreground package of [displayId] for per-app redaction rules; null when unknown. */
    private suspend fun packageOf(displayId: Int): String? = screenAccess.foreground(displayId)

    /**
     * What currently has focus on [t]'s display. The accessibility window list is cheapest; the
     * shell/task fallbacks cover a disabled accessibility service (main display via dumpsys, agent
     * display via the shell service's task list).
     */
    private suspend fun foreground(t: ScreenTarget): String? = screenAccess.foreground(t.displayId)

    /** Enter/Search in the focused field: accessibility IME action, DSH keyboard, then Shizuku keyevent. Returns how, or null. */
    private suspend fun pressEnter(search: Boolean, d: Int, r: Read?): String? {
        if (shellKey(66, d)) return "Enter (shell)"
        val a11y = DshAccessibilityService.instance.takeIf { controlMode().a11yScreen }
        if (d == Display.DEFAULT_DISPLAY) {
            if (a11y?.pressImeAction(search) == true) return if (search) "Search" else "Enter"
        } else if (r != null && Build.VERSION.SDK_INT >= 30) {
            // The agent screen has its own focus: act on its focused field directly.
            val f = r.snap.nodes.firstOrNull { it.isEditable && it.isFocused }
            if (f != null && f.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)) return if (search) "Search" else "Enter"
        }
        return null
    }
}

/** D-2: shell `input swipe` geometry, shared by screen_swipe and screen_scroll when no accessibility tree exists. */
internal object SwipeFallback {
    private val DIRECTIONS = setOf("down", "up", "left", "right")
    private const val OUTPUT_LIMIT = 400

    fun argv(displayId: Int, x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long): List<String> =
        listOf("input", "-d", displayId.toString(), "swipe", x1.toString(), y1.toString(), x2.toString(), y2.toString(), durationMs.toString())

    /** Rejects anything outside down/up/left/right instead of silently treating it as left. */
    fun validDirection(dir: String?): String =
        dir?.takeIf { it in DIRECTIONS } ?: throw InvalidArgsException(
            "Invalid direction '${dir ?: ""}'; use one of: down, up, left, right")

    /** Maps a finished shell `input swipe` to a ToolResult: failures carry code and output for the model. */
    fun result(kind: String, successText: String, shell: ShellResult): ToolResult {
        if (shell.code == 0) return ToolResult.text(successText)
        val output = shell.output.trim().take(OUTPUT_LIMIT)
        val detail = if (output.isEmpty()) "" else "; output: $output" + if (shell.output.trim().length > OUTPUT_LIMIT) "…" else ""
        return ToolResult.error("${kind}_failed",
            "$kind failed via shell input (exit code ${shell.code})$detail. Check the screen and retry, or use accessibility/shell access.")
    }

    /** Center-based scroll geometry, matching the accessibility path (30% of each axis). */
    fun scrollPoints(dir: String, width: Int, height: Int): IntArray {
        val d = validDirection(dir)
        val cx = width / 2; val cy = height / 2
        val dy = (height * 0.3f).toInt(); val dx = (width * 0.3f).toInt()
        return when (d) {
            "down" -> intArrayOf(cx, cy + dy, cx, cy - dy)
            "up" -> intArrayOf(cx, cy - dy, cx, cy + dy)
            "right" -> intArrayOf(cx + dx, cy, cx - dx, cy)
            else -> intArrayOf(cx - dx, cy, cx + dx, cy)
        }
    }
}
