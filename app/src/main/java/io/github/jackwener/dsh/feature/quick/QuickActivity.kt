package io.github.jackwener.dsh.feature.quick

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import io.github.jackwener.dsh.MainActivity
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.designsystem.dshBackground
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshTheme
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.DshSize
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.Whale
import io.github.jackwener.dsh.core.designsystem.elevated
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.session.PanelSession
import io.github.jackwener.dsh.core.session.RowStatus
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.service.ProactiveCoordinator
import io.github.jackwener.dsh.feature.conversation.ChatStream
import io.github.jackwener.dsh.feature.conversation.ComposerSlot
import io.github.jackwener.dsh.feature.conversation.QuickViewModel
import io.github.jackwener.dsh.feature.conversation.addFile
import io.github.jackwener.dsh.feature.conversation.addBitmap
import io.github.jackwener.dsh.feature.conversation.addImages
import io.github.jackwener.dsh.feature.conversation.draftFor
import io.github.jackwener.dsh.feature.conversation.rememberComposerState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/**
 * The summon-anywhere panel (floating ball, QS tile, assistant gesture, share sheet, RUN_TASK):
 * a compact dsh card with the current run's progress and the same composer slot (approval /
 * permission / question cards appear as an inline header above the composer, exactly as on the
 * home screen, so incoming cards never drop focus, caret or IME mid-typing).
 *
 * singleInstance: a summon while the panel is alive arrives in [onNewIntent]. A plain summon
 * keeps (or, after a dismiss, reopens) the recent panel session, so the run started here stays
 * visible; a share or RUN_TASK starts a fresh one. Intents are handled once — never again on
 * rotation (the ViewModel survives).
 */
@AndroidEntryPoint
class QuickActivity : ComponentActivity() {
    @Inject lateinit var settingsRepo: SettingsRepository
    @Inject lateinit var store: SessionStore
    @Inject lateinit var quickCapture: QuickScreenCapture
    @Inject lateinit var proactive: ProactiveCoordinator
    private val vm: QuickViewModel by viewModels()
    private var useContext by mutableStateOf(false)
    /** B07 指给我看: the in-flight/last guide suggestion for the page this panel was summoned on. */
    private var guide by mutableStateOf<ProactiveCoordinator.Guide.Suggestion?>(null)
    private var guideBusy by mutableStateOf(false)
    private var guideJob: Job? = null
    /** Bumped when a summon asks to start listening (not saved: a rotation does not listen again). */
    private var listenRequest by mutableIntStateOf(0)
    /** The in-flight screen-context read; a later intent replaces the one before it. */
    private var contextJob: Job? = null

    /** Android 10–12: the in-app language (AppLanguage); 13+ does it itself. */
    override fun attachBaseContext(newBase: android.content.Context) = super.attachBaseContext(io.github.jackwener.dsh.core.platform.AppLanguage.wrap(newBase))

    override fun onCreate(savedInstanceState: Bundle?) {
        val fresh = savedInstanceState == null
        super.onCreate(savedInstanceState)
        // RUN_TASK comes from another app: never attach what is on screen to its task.
        if (fresh) captureContext(intent)
        enableEdgeToEdge()
        if (fresh) {
            val reopened = !isShareOrTask(intent) && (intent.hasExtra(EXTRA_SESSION) || reopenRecent())
            handleIntent(intent, freshPanel = true, reopened)
        } else useContext = ScreenContext.text != null && savedInstanceState.getBoolean(STATE_USE_CONTEXT, false)
        setContent {
            val loaded by settingsRepo.settings.collectAsStateWithLifecycle(null)
            // Wait for the stored theme: no one-frame flash of the default theme.
            val settings = loaded ?: return@setContent
            DshTheme(settings.theme, settings.themePack, settings.customThemePacks, settings.fontScale) {
                val c = Dsh.colors
                val live by vm.live.collectAsStateWithLifecycle()
                val conv by vm.conversation.collectAsStateWithLifecycle()
                val composer = rememberComposerState(live.sessionId)
                val list = rememberLazyListState()
                var confirmStop by remember { mutableStateOf(false) }
                LaunchedEffect(live.running, live.held) { if (!live.running && !live.held) confirmStop = false }
                // A tap on the dim area dismisses, unless that would drop a draft or hide a run in progress.
                val dismissable = composer.isEmpty && !live.running
                Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { if (dismissable) finish() }
                    .statusBarsPadding(), contentAlignment = Alignment.BottomCenter) {
                    Column(
                        Modifier.widthIn(max = 600.dp).fillMaxWidth().imePadding().navigationBarsPadding().padding(8.dp)
                            .elevated(Radius.panel, c.borderL2, 12.dp).clip(Radius.panel).dshBackground()
                            .clickable(remember { MutableInteractionSource() }, null) {}.padding(bottom = 8.dp),
                    ) {
                        Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 6.dp, top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                            Whale(width = 20.dp)
                            Spacer(Modifier.width(8.dp))
                            Text(live.title.ifBlank { stringResource(R.string.app_name) }, Modifier.weight(1f), style = DshType.s14m, color = c.labelPrimary,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                            // A continued conversation is one tap from a fresh one (not while it runs: #39).
                            if (!conv.isEmpty && !live.running && !live.held) IconBtn(R.drawable.dsw_new_chat_outline, { vm.newSession() }, size = DshSize.Touch, contentDescription = stringResource(R.string.new_session))
                            if (live.held) IconBtn(R.drawable.dsw_play_outline, { vm.resume() }, size = DshSize.Touch, contentDescription = stringResource(R.string.continue_task))
                            if (live.running) IconBtn(R.drawable.dsw_pause_outline, { vm.hold() }, size = DshSize.Touch, contentDescription = stringResource(R.string.hold_turn))
                            if (live.running) IconBtn(R.drawable.dsw_stop_fill, { confirmStop = true }, size = DshSize.Touch, contentDescription = stringResource(R.string.ball_stop))
                            IconBtn(R.drawable.dsw_right_up_outline, { open(vm.id) }, size = DshSize.Touch, contentDescription = stringResource(R.string.open_in_app))
                            IconBtn(R.drawable.dsw_close_outline, { finish() }, size = DshSize.Touch, contentDescription = stringResource(R.string.close))
                        }
                        // Destructive stop needs an explicit second step (§16.4); an inline bar keeps focus/IME untouched.
                        if (confirmStop && live.running) Row(
                            Modifier.fillMaxWidth().heightIn(min = DshSize.Touch).padding(horizontal = 16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(stringResource(R.string.stop_confirm), Modifier.weight(1f), style = DshType.xs13, color = c.labelSecondary, maxLines = 2)
                            DButton(stringResource(R.string.ball_mini_stop), { confirmStop = false; vm.stop() }, size = BtnSize.Sm, variant = BtnVariant.Danger)
                            DButton(stringResource(R.string.cancel), { confirmStop = false }, size = BtnSize.Sm, variant = BtnVariant.Outline)
                        }
                        if (useContext && ScreenContext.packageName != null) Row(Modifier.padding(horizontal = 16.dp, vertical = 2.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(Modifier.weight(1f).clip(Radius.sm).background(c.selector)
                                .pressable({ useContext = false }, Radius.sm).padding(horizontal = 8.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                DIcon(R.drawable.dsw_fullscreen_outline, size = 12.dp, tint = c.labelSecondary)
                                Text(stringResource(R.string.current_page, appLabel(ScreenContext.packageName!!)), style = DshType.xxs12, color = c.labelSecondary)
                                DIcon(R.drawable.dsw_close_outline, size = 10.dp, tint = c.labelTertiary, contentDescription = stringResource(R.string.remove_attachment))
                            }
                            // B07 指给我看: a read-only suggestion about the current page (the guide entry, §3.1).
                            Text(stringResource(R.string.proactive_chip_adopt), Modifier.clip(Radius.sm).background(c.selector)
                                .heightIn(min = DshSize.Touch)
                                .pressable({ requestGuide(composer.text) }, Radius.sm, enabled = !guideBusy).padding(horizontal = 8.dp, vertical = 4.dp),
                                style = DshType.xxs12, color = if (guideBusy) c.labelTertiary else c.labelSecondary)
                        }
                        guide?.let { g ->
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).clip(Radius.sm).background(c.selector).padding(8.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Column(Modifier.weight(1f)) {
                                    Text(g.say, style = DshType.xxs12, color = c.labelPrimary)
                                    g.why?.takeIf { it.isNotBlank() }?.let {
                                        Text(it, style = DshType.xxs12, color = c.labelTertiary, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    }
                                }
                                Text(stringResource(R.string.proactive_chip_adopt), Modifier.clip(Radius.sm).background(c.selector)
                                    .heightIn(min = DshSize.Touch)
                                    .pressable({ adoptGuide(g) }, Radius.sm).padding(horizontal = 8.dp, vertical = 4.dp),
                                    style = DshType.xxs12, color = c.labelSecondary)
                                DIcon(R.drawable.dsw_close_outline, size = 12.dp, tint = c.labelTertiary,
                                    contentDescription = stringResource(R.string.close),
                                    modifier = Modifier.heightIn(min = DshSize.Touch).pressable({ closeGuide(g) }))
                            }
                        }
                        if (!conv.isEmpty || live.running) {
                            // weight(fill = false): the stream gives way first, so the composer / approval buttons stay on screen.
                            ChatStream(conv, live, settings.workDetails, list, onInspect = { open(vm.id) }, onRetry = vm::retry, onContinue = { vm.continueTask() }, onOpenSettings = { openSettings(it) },
                                modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 380.dp), compact = true,
                                draftFlow = vm.liveDraft,
                                cards = remember(live.sessionId, composer) {
                                    vm.cardHost(live.sessionId, live.hostId != null, { composer.text = listOf(composer.text, it).filter(String::isNotBlank).joinToString("\n") }, null)
                                })
                        }
                        Box(Modifier.padding(horizontal = 8.dp, vertical = 4.dp)) {
                            ComposerSlot(vm, composer, settings, live, conv, hero = false, prepare = { text ->
                                PanelSession.remember(this@QuickActivity, vm.id)
                                // Leave plugin slash commands intact (#100): prepending screen context turns them into plain chat text.
                                if (io.github.jackwener.dsh.core.extensions.PluginCommand.nameOf(text) != null) return@ComposerSlot text
                                val ctx = if (useContext && ScreenContext.text != null)
                                    "[The user summoned you while looking at ${ScreenContext.packageName}. Screen content:]\n${ScreenContext.text}\n" else ""
                                useContext = false
                                if (ctx.isBlank()) text else "$ctx\n$text"
                            }, listenRequest = listenRequest)
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureContext(intent)
        val reopened = if (!isShareOrTask(intent) && !intent.hasExtra(EXTRA_SESSION) && !vm.live.value.running && draftFor(vm.id, applicationContext).isEmpty) reopenRecent() else false
        handleIntent(intent, freshPanel = false, reopened = reopened || true)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean(STATE_USE_CONTEXT, useContext)
    }

    override fun onStop() {
        super.onStop()
        PanelSession.touch(this, vm.id)
    }

    private fun isShareOrTask(i: Intent) = i.action == Intent.ACTION_SEND || i.action == Intent.ACTION_SEND_MULTIPLE || i.action == ACTION_RUN_TASK

    /**
     * Reads what is on screen for the summon. The read itself can take seconds on a busy screen, so
     * it runs off the main thread: awaiting it under runBlocking froze the panel (and ANR'd the app)
     * the moment the floating menu opened a conversation.
     */
    private fun captureContext(i: Intent) {
        contextJob?.cancel()
        when {
            i.getBooleanExtra(EXTRA_FROM_ASSIST, false) -> {
                // Default-assistant AssistStructure text: privacy (block list + redaction) applies
                // before it can enter the composer or a conversation.
                useContext = false
                contextJob = lifecycleScope.launch {
                    val s = settingsRepo.currentCached() ?: withContext(Dispatchers.IO) { settingsRepo.current() }
                    ScreenContext.applyPrivacy(s.screenBlocked, s.screenRedactionPatterns, s.screenRedactionByApp)
                    useContext = ScreenContext.text != null
                }
            }
            // A double tap on the floating ball captured the screen itself, before the ball was shown
            // again: there is nothing to read.
            i.getBooleanExtra(EXTRA_SCREEN, false) -> useContext = ScreenContext.text != null
            i.action == ACTION_RUN_TASK -> useContext = false
            else -> {
                useContext = false
                contextJob = lifecycleScope.launch {
                    useContext = withContext(Dispatchers.IO) { quickCapture.captureText() } != null
                }
            }
        }
    }

    /**
     * A plain summon continues the latest of the panel's last session and the one the app was showing when
     * the user left it (#83), if it is still running or was left in the last 10 minutes ([PanelSession]; a
     * deleted one is forgotten).
     */
    private fun reopenRecent(): Boolean {
        val id = PanelSession.reopen(this, System.currentTimeMillis()) { store.status.value[it].let { s -> s != null && s != RowStatus.Idle } } ?: return false
        vm.open(id)
        return true
    }

    /**
     * Floating-ball double tap: the screenshot goes into the composer of the most recent conversation
     * (the panel's own, else one used in the last 10 minutes, else a new one); the screen text rides
     * along as the 当前页面 chip.
     */
    private fun attachScreen(reopened: Boolean) {
        val shot = ScreenContext.takeShot()
        lifecycleScope.launch {
            if (!reopened && draftFor(vm.id, applicationContext).isEmpty) store.conversations.first().filter { !it.archived }.maxByOrNull { it.updatedAt }
                ?.takeIf { System.currentTimeMillis() - it.updatedAt < PanelSession.RECENT_MS }?.let { vm.open(it.id) }
            shot?.let { addBitmap(draftFor(vm.id, applicationContext), it) }
        }
    }

    /** A share or RUN_TASK goes to a fresh session unless the current one is still untouched. */
    private fun freshSessionIfUsed() {
        if (vm.live.value.running || vm.live.value.events.isNotEmpty() || !draftFor(vm.id, applicationContext).isEmpty) vm.newSession()
    }

    /** B07 引导: one read-only model call about the current page; the panel shows a compact card. */
    private fun requestGuide(composerText: String) {
        if (guideBusy) return
        guideBusy = true
        guide = null
        val goal = composerText.ifBlank { getString(R.string.guide_default_goal) }
        guideJob?.cancel()
        guideJob = lifecycleScope.launch {
            val outcome = proactive.guide(goal)
            guideBusy = false
            when (outcome) {
                is ProactiveCoordinator.Guide.Suggestion -> guide = outcome
                else -> Toast.makeText(applicationContext, getString(R.string.guide_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Adoption re-reads the page: the node must still be there; then the panel closes and the highlight shows. */
    private fun adoptGuide(g: ProactiveCoordinator.Guide.Suggestion) {
        proactive.adoptGuide(g, onValidated = { finish() },
            onInvalidated = { Toast.makeText(applicationContext, getString(R.string.guide_adopt_failed), Toast.LENGTH_SHORT).show() })
    }

    /** Closing the card only counts as an ignore (guide has no per-app 不再提示, §3.1). */
    private fun closeGuide(g: ProactiveCoordinator.Guide.Suggestion) {
        guide = null
        proactive.guideDismissed(g.pkg)
    }

    private fun handleIntent(i: Intent, freshPanel: Boolean, reopened: Boolean) {
        if (i.getBooleanExtra(EXTRA_NEW_SESSION, false)) { vm.newSession(); return }
        // Ongoing notification tap: resolve the conversation that needs the user or runs right now.
        if (i.getBooleanExtra(EXTRA_OPEN_RUNNING, false)) {
            io.github.jackwener.dsh.service.TapTargets.running(store.status.value)?.let { vm.open(it) }
            return
        }
        // The floating ball / capsule during a run started here: exactly that conversation (#39).
        i.getStringExtra(EXTRA_SESSION)?.let { id -> if (id != vm.id) vm.open(id); return }
        if (i.getBooleanExtra(EXTRA_VOICE, false)) listenRequest++
        else if (i.getBooleanExtra(EXTRA_FROM_ASSIST, false)) lifecycleScope.launch { if (settingsRepo.current().voiceOnAssist) listenRequest++ }
        if (i.getBooleanExtra(EXTRA_SCREEN, false)) return attachScreen(reopened)
        if (i.action == ACTION_RUN_TASK) {
            val task = i.getStringExtra(EXTRA_TASK)?.takeIf { it.isNotBlank() } ?: return
            lifecycleScope.launch {
                // 允许其他 App 调用 (Settings → General → entry points) is off by default.
                if (settingsRepo.current().allowExternalApps) { freshSessionIfUsed(); vm.send(task) }
                else {
                    Toast.makeText(applicationContext, getString(R.string.external_refused, callerLabel()), Toast.LENGTH_LONG).show()
                    if (freshPanel) finish()
                }
            }
            return
        }
        if (i.action != Intent.ACTION_SEND && i.action != Intent.ACTION_SEND_MULTIPLE) return
        // Shared content goes into the composer, where the user sees it and can edit or remove it.
        freshSessionIfUsed()
        val draft = draftFor(vm.id, applicationContext)
        val text = listOfNotNull(i.getStringExtra(Intent.EXTRA_SUBJECT), i.getStringExtra(Intent.EXTRA_TEXT)).distinct().joinToString("\n")
        if (text.isNotBlank()) draft.text = (draft.text + (if (draft.text.isBlank()) "" else "\n") + text).trim()
        @Suppress("DEPRECATION")
        val uris: List<Uri> = if (i.action == Intent.ACTION_SEND) listOfNotNull(i.getParcelableExtra(Intent.EXTRA_STREAM))
            else i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM) ?: emptyList()
        if (uris.isEmpty()) return
        val (images, files) = uris.partition { (contentResolver.getType(it) ?: i.type ?: "").startsWith("image/") }
        // Content URIs are only readable while we hold the grant: decode / copy them now.
        lifecycleScope.launch {
            if (images.isNotEmpty()) addImages(this@QuickActivity, draft, images)
            files.forEach { addFile(this@QuickActivity, draft, it) }
        }
    }

    private fun open(sessionId: String?) {
        startActivity(Intent(this, MainActivity::class.java).apply { sessionId?.let { putExtra(MainActivity.EXTRA_SESSION, it) } }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    /** Error-row actions (登录 / 添加 API Key / 打开自检) open the matching Settings page in the app. */
    private fun openSettings(section: String) {
        startActivity(Intent(this, MainActivity::class.java).putExtra(MainActivity.EXTRA_SECTION, section).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    private fun callerLabel(): String = referrer?.host?.let(::appLabel) ?: getString(R.string.external_unknown_app)

    private fun appLabel(pkg: String) = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString() }.getOrDefault(pkg)

    override fun onDestroy() {
        guideJob?.cancel()
        if (isFinishing) ScreenContext.clear()
        super.onDestroy()
    }

    companion object {
        const val EXTRA_FROM_ASSIST = "from_assist"
        /** Set by the floating ball's double tap: ScreenContext holds a fresh screenshot and screen text. */
        const val EXTRA_SCREEN = "screen"
        /** Open listening (floating ball long-press). */
        const val EXTRA_VOICE = "voice"
        const val ACTION_RUN_TASK = "io.github.jackwener.dsh.RUN_TASK"
        const val EXTRA_TASK = "task"
        /** Open this panel conversation (the floating ball while a run started here goes on). */
        const val EXTRA_SESSION = "session"
        /** Ongoing notification tap (Notifications.openRunning): resolve the running conversation at tap time. */
        const val EXTRA_OPEN_RUNNING = "open_running"
        /** Start a fresh conversation from the floating menu without touching the current draft. */
        const val EXTRA_NEW_SESSION = "new_session"
        private const val STATE_USE_CONTEXT = "use_context"
    }
}
