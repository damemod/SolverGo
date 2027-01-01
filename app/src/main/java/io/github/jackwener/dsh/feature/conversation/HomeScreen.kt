package io.github.jackwener.dsh.feature.conversation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import io.github.jackwener.dsh.core.designsystem.dshBackground
import io.github.jackwener.dsh.core.designsystem.LocalReducedMotion
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.ConversationMetrics
import io.github.jackwener.dsh.core.designsystem.DshHeroArt
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.MenuDivider
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.designsystem.Whale
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.data.TaskMacro
import io.github.jackwener.dsh.feature.trajectory.TrajectoryView

/**
 * The single home screen: the conversation, with the dsh sidebar as a progressive translating drawer and a
 * 对话 / 轨迹 toggle for the same session.
 */
@Composable
fun HomeScreen(
    vm: HomeViewModel,
    onSettings: (String?) -> Unit,
    onAutomation: () -> Unit,
    onOverview: () -> Unit = {},
    onEngine: () -> Unit = {},
    onCapability: () -> Unit = {},
    onPanel: (String) -> Unit = {},
) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    var drawerStop by rememberSaveable { mutableStateOf(DrawerStop.entries.getOrElse(settings.drawerStop) { DrawerStop.Closed }) }
    LaunchedEffect(settings.drawerStop) {
        drawerStop = DrawerStop.entries.getOrElse(settings.drawerStop) { DrawerStop.Closed }
    }
    // 1档 (Rail) is a persistent workspace state: navigation, rotation and process recreation keep it.
    val changeStop: (DrawerStop) -> Unit = { next -> drawerStop = next; vm.setDrawerStop(next.ordinal) }
    val sessions by vm.sessions.collectAsStateWithLifecycle()
    val searchHits by vm.searchHits.collectAsStateWithLifecycle()
    val status by vm.rowStatus.collectAsStateWithLifecycle()
    val currentId by vm.currentId.collectAsStateWithLifecycle()
    val workspaceHost by vm.workspace.collectAsStateWithLifecycle()
    val workingDirectory by vm.workingDirectory.collectAsStateWithLifecycle()
    // Transient layers close before Back leaves home (BackHandlerAllowlistTest): the open drawer.
    // One Back closes the drawer completely (Rail and Full → Closed, P-UX-12 §2.2) and goes through
    // the same persisted entry as drags, so Back cannot leave display and settings disagreeing.
    BackHandler(drawerStop != DrawerStop.Closed) {
        changeStop(DrawerMetrics.backTarget(drawerStop))
    }
    // Pulling / opening the sidebar takes the keyboard with it, but the draft stays in the composer.
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(drawerStop) {
        if (drawerStop != DrawerStop.Closed) {
            keyboard?.hide()
            focusManager.clearFocus()
        }
    }
    // Back in front with a conversation open (e.g. from the launcher after a background run): it is seen now.
    LifecycleResumeEffect(currentId) { vm.markSeen(); onPauseOrDispose {} }
    // Leaving the app: the floating ball / quick panel continues this conversation (#83); a new empty one is nothing to continue.
    val context = androidx.compose.ui.platform.LocalContext.current
    val home = remember { io.github.jackwener.dsh.core.platform.Workspace.home(context) }
    val toast = { res: Int -> android.widget.Toast.makeText(context, res, android.widget.Toast.LENGTH_LONG).show() }
    val pickWorkingDir = rememberWorkingDirPicker(vm, workingDirectory, home, toast)
    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
        io.github.jackwener.dsh.core.session.PanelSession.leftApp(context, vm.id.takeIf { !vm.conversation.value.isEmpty })
    }
    ProgressiveDrawer(
        stop = drawerStop,
        onStopChange = changeStop,
        drawerContent = { onClose ->
            SessionDrawer(
                sessions, status, currentId,
                onNew = { vm.newSession(null); onClose() },
                onOpen = { id, seq -> if (seq != null) vm.openHit(id, seq) else vm.open(id); onClose() },
                onAutomation = { onClose(); onAutomation() },
                onOverview = { onClose(); onOverview() },
                onEngine = { onClose(); onEngine() },
                panels = vm.panelPages.collectAsStateWithLifecycle().value,
                onPanel = { id -> onClose(); onPanel(id) },
                onSettings = { section -> onClose(); onSettings(section) },
                onClose = onClose,
                onRename = vm::rename, onPin = vm::pin, onMute = vm::mute, onArchive = vm::archive, onDelete = vm::delete,
                onExport = { id -> vm.exportSession(id, context) },
                searchHits = searchHits, onSearchQuery = vm::onSearchQuery,
                workspace = {
                    val ws by vm.workspace.collectAsStateWithLifecycle()
                    val hosts by vm.hosts.collectAsStateWithLifecycle()
                    val states by vm.remoteStates.collectAsStateWithLifecycle()
                    WorkspaceSwitcher(ws, hosts, states, onSelect = { vm.setWorkspace(it) },
                        onManage = { onClose(); onSettings("Remote") })
                },
                onPickWorkingDirectory = if (workspaceHost == null) pickWorkingDir else null,
                workingDirectoryLabel = workingDirectory?.takeIf { workspaceHost == null }
                    ?.let { io.github.jackwener.dsh.core.platform.Workspace.displayPath(home.path, it) },
            )
        },
        railContent = { onExpand ->
            DrawerRail(
                onNew = { vm.newSession(null) },
                onSessions = onExpand,
                onAutomation = onAutomation,
                onOverview = onOverview,
                onEngine = onEngine,
                onPlugins = { onSettings("Extensions") },
                onSettings = { onSettings(null) },
            )
        },
    ) {
        ConversationPane(vm, onMenu = { changeStop(DrawerStop.Full) }, onSettings = onSettings, onAutomation = onAutomation, onCapability = onCapability)
    }
}

@Composable
private fun ConversationPane(vm: HomeViewModel, onMenu: () -> Unit, onSettings: (String?) -> Unit, onAutomation: () -> Unit, onCapability: () -> Unit) {
    val focusManager = LocalFocusManager.current
    val c = Dsh.colors
    val live by vm.live.collectAsStateWithLifecycle()
    val conv by vm.conversation.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val view by vm.view.collectAsStateWithLifecycle()
    val prefill by vm.prefill.collectAsStateWithLifecycle()
    val lineage by vm.lineage.collectAsStateWithLifecycle()
    val jump by vm.jump.collectAsStateWithLifecycle()
    val grants by vm.grants.collectAsStateWithLifecycle()
    val intentGrants by vm.intentGrants.collectAsStateWithLifecycle()
    val approvedCalls by vm.approvedCalls.collectAsStateWithLifecycle()
    var securityOpen by remember { mutableStateOf(false) }
    var auditOpen by remember { mutableStateOf(false) }
    var grantsOpen by remember { mutableStateOf(false) }
    val composer = rememberComposerState(live.sessionId)
    val inputOwner = "composer@${System.identityHashCode(composer)}"
    // Focus state lives here so tapping outside the composer can collapse it back to the thin
    // capsule. The composer's window bounds decide whether a tap belongs to it.
    var composerFocused by remember { mutableStateOf(false) }
    var composerBounds by remember { mutableStateOf(Rect.Zero) }
    var paneCoordinates by remember { mutableStateOf<LayoutCoordinates?>(null) }
    LaunchedEffect(live.sessionId, view) {
        composerFocused = false
        io.github.jackwener.dsh.core.platform.DshUi.setUserTyping(false, inputOwner)
        focusManager.clearFocus()
    }
    DisposableEffect(inputOwner) { onDispose { io.github.jackwener.dsh.core.platform.DshUi.clearInput(inputOwner) } }
    // 编辑 / 重试 / 从这里分叉 (#2): each makes a new conversation (dsh's fork), shown right away.
    val actions = remember(vm, composer) {
        MessageActions(
            onEdit = { u -> u.messageId?.let { composer.edit(EditTarget(it, u.attachments), u.text) } },
            onRetry = { u -> u.messageId?.let { vm.resend(it, io.github.jackwener.dsh.core.session.ForkKind.Retry, u.text, emptyList(), u.attachments) } },
            onFork = { turns, t -> vm.fork(io.github.jackwener.dsh.core.session.Forks.nextMessageId(turns, t)) },
        )
    }
    LaunchedEffect(prefill, live.sessionId) {
        if (live.sessionId == vm.id) prefill?.let { composer.text = it; vm.prefill.value = null }
    }
    val empty = conv.isEmpty && !live.running && !live.runningCommand
    // …and 轨迹, a view of the same session (not a page): Back returns to 对话.
    BackHandler(view == SessionView.Trajectory) { vm.view.value = SessionView.Chat }
    // While the run waits on the user (approval / question / permission / takeover card) nothing is
    // happening, so stop the "working" animations: the UI settles to idle, which also lets
    // accessibility services and UI automation read the card's buttons.
    val waitingOnUser = live.approval != null || live.question != null || live.permission != null || live.takeover != null
    CompositionLocalProvider(LocalReducedMotion provides (LocalReducedMotion.current || waitingOnUser)) {
    Column(
        Modifier.fillMaxSize().dshBackground().statusBarsPadding()
            .onGloballyPositioned { paneCoordinates = it }
            .pointerInput(Unit) {
                // Observe taps in the Initial pass without consuming: every child button/gesture
                // still runs, and a tap outside the composer clears focus.
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    var up = down.position
                    var moved = false
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if ((change.position - down.position).getDistance() > viewConfiguration.touchSlop) moved = true
                        if (!change.pressed) { up = change.position; break }
                    }
                    if (!moved) {
                        val window = paneCoordinates?.localToWindow(up) ?: up
                        if (!composerBounds.contains(window)) {
                            composerFocused = false
                            io.github.jackwener.dsh.core.platform.DshUi.setUserTyping(false, inputOwner)
                            focusManager.clearFocus()
                        }
                    }
                }
            },
    ) {
        if (auditOpen) AuditSheet(conv.audit,
            onInspect = { callId -> auditOpen = false; vm.inspect(callId) },
            onDismiss = { auditOpen = false })
        if (grantsOpen) GrantsSheet(grants, onRevoke = vm::revokeGrant, onRevokeAll = vm::revokeAllGrants, onDismiss = { grantsOpen = false },
            approvedCalls = approvedCalls, onRevokeApproved = vm::revokeApprovedCall,
            experienceEnabled = vm.settings.value.experienceEnabled, onExperienceEnabled = vm::setExperienceEnabled,
            screenTrusted = vm.trustedScreenTargets(live.sessionId), screenEpoch = live.untrustedEpoch,
            onRevokeScreenTarget = { vm.revokeScreenTarget(live.sessionId, it) },
            intentGrants = intentGrants, onRevokeIntent = vm::revokeIntentGrant)
        Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(R.drawable.dsw_panel_left_outline, onMenu, size = 40.dp, iconSize = 18.dp, tint = c.labelPrimary, capsule = true,
                contentDescription = stringResource(R.string.open_sidebar))
            Text(if (empty) "" else live.title.ifBlank { conv.turns.firstOrNull()?.user?.text?.lineSequence()?.firstOrNull() ?: stringResource(R.string.new_session) },
                Modifier.weight(1f).padding(horizontal = 4.dp), style = DshType.s14m, color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // Remote mode (#51): which computer this conversation runs on, and its link.
            val remote by vm.remote.collectAsStateWithLifecycle()
            remote?.let { RemoteBadge(it, onDisconnect = { vm.disconnectRemote() }, onHostSettings = { onSettings("Remote") }) }
            // High-frequency security entries stay one tap away inside a conversation.
            // Shield highlight and the grants menu line share one count over all four grant
            // families (B02 P-A1-06): scopes + intents + remembered calls + current-epoch screens.
            val screenTargets = vm.trustedScreenTargets(live.sessionId)
            val grantTotal = remember(grants, intentGrants, approvedCalls, screenTargets, live.untrustedEpoch) {
                io.github.jackwener.dsh.core.session.GrantsSummary.count(grants.size, intentGrants.size, approvedCalls,
                    appVersion = io.github.jackwener.dsh.BuildConfig.VERSION_CODE,
                    screenTrusted = screenTargets, screenEpoch = live.untrustedEpoch).total
            }
            if (!empty) Box {
                IconBtn(R.drawable.dsw_shield_outline,
                    { securityOpen = true }, size = 40.dp, iconSize = 18.dp,
                    capsule = true,
                    tint = if (grantTotal > 0 || conv.audit.isNotEmpty()) c.business else c.labelSecondary,
                    contentDescription = stringResource(R.string.security_menu_title))
                DMenu(securityOpen, { securityOpen = false }) {
                    if (conv.audit.isNotEmpty()) MenuItem(stringResource(R.string.audit_cmd), { securityOpen = false; auditOpen = true },
                        R.drawable.dsw_checklist_outline, stringResource(R.string.audit_cmd_desc, conv.audit.size))
                    MenuItem(stringResource(R.string.grants_cmd), { securityOpen = false; grantsOpen = true },
                        R.drawable.dsw_perm_auto_review, stringResource(R.string.grants_cmd_desc, grantTotal))
                    MenuDivider()
                    MenuItem(stringResource(R.string.capability_title), { securityOpen = false; onCapability() },
                        R.drawable.dsw_shield_outline, stringResource(R.string.capability_menu_desc))
                    MenuItem(stringResource(R.string.set_privacy), { securityOpen = false; onSettings("Privacy") },
                        R.drawable.dsw_shield_outline, stringResource(R.string.set_privacy))
                }
            }
            // 对话 / 轨迹: one icon toggle instead of a segmented control, so the title keeps its room at 360 dp.
            if (!empty) {
                val traj = view == SessionView.Trajectory
                IconBtn(if (traj) R.drawable.dsw_flat_list_outline else R.drawable.dsw_inspect_outline,
                    { vm.view.value = if (traj) SessionView.Chat else SessionView.Trajectory }, size = 40.dp, iconSize = 18.dp,
                    capsule = true,
                    tint = if (traj) c.labelPrimary else c.labelSecondary,
                    contentDescription = stringResource(if (traj) R.string.view_chat else R.string.view_trajectory))
            }
            // Nothing to leave on the empty home, so no 新会话 there.
            if (!empty) IconBtn(R.drawable.dsw_new_chat_outline, { vm.newSession(null) }, size = 40.dp, iconSize = 18.dp,
                tint = c.labelPrimary, capsule = true, contentDescription = stringResource(R.string.new_session))
        }
        val agentDisplay by vm.visibleAgentDisplay.collectAsStateWithLifecycle()
        agentDisplay?.let { (sid, displayId) -> AgentPreview(vm, displayId, sid, sid == vm.id) }
        // Each conversation's list position and tail-following outlive 轨迹 and switching away (#76).
        val streams = rememberSaveableStateHolder()
            Box(Modifier.weight(1f).fillMaxWidth()) {
            AnimatedContent(Triple(view, empty, live.sessionId), transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "pane") { (v, isEmpty, sid) ->
                when {
                    v == SessionView.Trajectory -> TrajectoryView(vm)
                    isEmpty -> EmptyHero(vm, composer, settings, live, conv, onAutomation, onSettings,
                            onCapability = onCapability,
                            focused = composerFocused, onFocusChange = { composerFocused = it; io.github.jackwener.dsh.core.platform.DshUi.setUserTyping(it, inputOwner) }, onComposerBounds = { composerBounds = it })
                    // One list state per session, so positions never leak across sessions.
                    else -> streams.SaveableStateProvider("chat/$sid") {
                        // Freeze outgoing pane's snapshot during crossfade so switching sessions never overwrites its saved scroll state (#76).
                        var snap by remember { mutableStateOf(Triple(conv, live, lineage)) }
                        if (live.sessionId == sid) snap = Triple(conv, live, lineage)
                        val (paneConv, paneLive, paneLineage) = snap
                        ChatStream(paneConv, paneLive, settings.workDetails, rememberLazyListState(), railStyle = settings.turnRailStyle, onInspect = vm::inspect, onRetry = vm::retry, onContinue = { vm.continueTask() }, onOpenSettings = { onSettings(it) }, modifier = Modifier.fillMaxSize(),
                            // A computer's stock dsh has no fork (android/session/fork, #51): no 编辑 / 重试 / 分叉 there.
                            actions = actions.takeIf { paneLive.hostId == null }, lineage = paneLineage, onOpenSession = vm::open,
                            // A1: a search hit jumps to the turn carrying this event seq (once).
                            jumpSeq = jump?.takeIf { it.first == sid }?.second,
                            onJumpConsumed = { vm.consumeJump(sid) },
                            draftFlow = vm.liveDraft,
                            autoFoldProcess = settings.autoFoldProcess,
                            cards = remember(paneLive.sessionId, paneLive.hostId, composer) {
                                vm.cardHost(paneLive.sessionId, paneLive.hostId != null, { composer.text = listOf(composer.text, it).filter(String::isNotBlank).joinToString("\n") }, onAutomation)
                            })
                    }
                }
            }
        }
        if (!empty && view == SessionView.Chat) BottomDock(vm, composer, settings, live, conv, onAutomation, onSettings,
            focused = composerFocused, onFocusChange = { composerFocused = it; io.github.jackwener.dsh.core.platform.DshUi.setUserTyping(it, inputOwner) }, onComposerBounds = { composerBounds = it })
        else if (view == SessionView.Trajectory) {
            // Trajectory has no composer: keep the run stoppable from here.
            if (live.running) Box(Modifier.fillMaxWidth().navigationBarsPadding().padding(8.dp), contentAlignment = Alignment.Center) {
                io.github.jackwener.dsh.core.designsystem.DButton(stringResource(R.string.stop_generating), { vm.stop() },
                    variant = io.github.jackwener.dsh.core.designsystem.BtnVariant.Outline, icon = R.drawable.dsw_stop_fill)
            } else Spacer(Modifier.navigationBarsPadding())
        }
    }
    }
}

/** dsh EmptyHero: original whale in a soft circular anchor + 探索未至之境 + composer below. No suggestion chips. */
@Composable
private fun EmptyHero(vm: HomeViewModel, composer: ComposerState, settings: Settings, live: SessionLive, conv: Conversation, onAutomation: () -> Unit, onSettings: (String?) -> Unit, onCapability: () -> Unit,
                     focused: Boolean, onFocusChange: (Boolean) -> Unit, onComposerBounds: (Rect) -> Unit) {
    val c = Dsh.colors
    val macros by vm.macros.collectAsStateWithLifecycle()
    var slotMacro by remember { mutableStateOf<TaskMacro?>(null) }
    var slots by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    fun fill(macro: TaskMacro, values: Map<String, String>) {
        val rendered = macro.render(values) ?: return
        composer.text = rendered
        composer.focusRequest++
        onFocusChange(true)
        slotMacro = null
    }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize()) {
        val metrics = remember(maxWidth) { ConversationMetrics.of(maxWidth) }
        Column(Modifier.fillMaxSize().imePadding().navigationBarsPadding().padding(horizontal = metrics.gutter).padding(bottom = 32.dp),
            verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
            DshHeroArt(metrics.heroArt)
            Spacer(Modifier.height(22.dp))
            Text(stringResource(R.string.hero_title), style = DshType.xl24, color = c.labelPrimary, textAlign = TextAlign.Center)
            // Remote mode (#51): the new conversation runs on this computer.
            val remote by vm.remote.collectAsStateWithLifecycle()
            remote?.host?.let { h ->
                Text(stringResource(R.string.remote_hero, h.name), Modifier.padding(top = 8.dp), style = DshType.xs13, color = c.labelTertiary)
            }
            Spacer(Modifier.height(28.dp))
            // Tapping outside the composer clears focus and returns it to the thin capsule even
            // when a draft is still held; tapping the capsule expands it again with the draft.
            val heroExpanded = focused
            BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                // New-session composer spans almost the full width (horizontal length, not height):
                // no unused side margins and no width jump when focus expands the editor.
                Box(Modifier.width((maxWidth - 12.dp).coerceAtLeast(200.dp))) {
                    ComposerSlot(vm, composer, settings, live, conv, hero = true, onAutomation = onAutomation,
                        onManageModes = { onSettings("Modes") }, onFocusChange = onFocusChange, expanded = heroExpanded,
                        onBounds = onComposerBounds)
                }
            }
            // Quiet exit to the read-only 能力与边界 page: one tap from the empty home, no card, no illustration.
            Spacer(Modifier.height(10.dp))
            DButton(stringResource(R.string.capability_title), onCapability, variant = BtnVariant.Ghost, icon = R.drawable.dsw_shield_outline)
            // User-created task macros: quick-fill the composer (never auto-send), with a small slot form.
            if (macros.isNotEmpty()) {
                Spacer(Modifier.height(14.dp))
                Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    macros.take(6).forEach { m ->
                        DButton(m.title, {
                            val required = m.requiredSlots
                            if (required.isEmpty()) fill(m, emptyMap())
                            else { slots = required.associateWith { "" }; slotMacro = m }
                        }, variant = BtnVariant.Outline, size = BtnSize.Sm)
                    }
                }
            }
            slotMacro?.let { m ->
                val required = m.requiredSlots
                DDialog(onDismiss = { slotMacro = null }, title = m.title, buttons = {
                    DButton(stringResource(R.string.cancel), { slotMacro = null }, variant = BtnVariant.Outline)
                    DButton(stringResource(R.string.macro_fill), { fill(m, slots) }, enabled = required.all { !slots[it].isNullOrBlank() })
                }) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        required.forEach { key ->
                            DInput(slots[key].orEmpty(), { slots = slots + (key to it) },
                                Modifier.fillMaxWidth().heightIn(min = 44.dp), placeholder = key)
                        }
                    }
                }
            }
        }
        // Quiet footer cue from the product image: slash commands + long-press floating ball.
        Text(
            stringResource(R.string.hero_footer_hint),
            Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(horizontal = 16.dp, vertical = 14.dp),
            style = DshType.xxs12, color = c.labelTertiary, textAlign = TextAlign.Center,
        )
    }
}

/** Bottom dock: [todo dock | queue dock] above the composer slot (approval ▸ permission ▸ question ▸ composer). */
@Composable
private fun BottomDock(vm: HomeViewModel, composer: ComposerState, settings: Settings, live: SessionLive, conv: Conversation, onAutomation: () -> Unit, onSettings: (String?) -> Unit,
                      focused: Boolean, onFocusChange: (Boolean) -> Unit, onComposerBounds: (Rect) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth().imePadding().navigationBarsPadding().padding(bottom = 4.dp)) {
        // Narrow by default like the product design; expands smoothly when focused or carrying content.
        val expanded = focused
        val metrics = remember(maxWidth) { io.github.jackwener.dsh.core.designsystem.ConversationMetrics.of(maxWidth) }
        val width by animateDpAsState(
            metrics.composerWidth(maxWidth, expanded, restFraction = 0.92f),
            tween(if (io.github.jackwener.dsh.core.designsystem.LocalReducedMotion.current)
                io.github.jackwener.dsh.core.designsystem.DshMotion.instant
            else io.github.jackwener.dsh.core.designsystem.DshMotion.standard, easing = FastOutSlowInEasing),
            label = "composer-width",
        )
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (live.running) TodoDock(conv.todos, writtenThisTurn = conv.turns.lastOrNull()?.let { it.status == io.github.jackwener.dsh.core.session.TurnStatus.Running && it.todos != null } == true)
            QueueDock(live.queue, onEdit = { q -> vm.removeQueued(q.id); composer.text = q.text }, onDelete = { vm.removeQueued(it.id) }, onSendNow = { vm.sendQueuedNow(it.id) })
            Box(Modifier.align(Alignment.CenterHorizontally).width(width)) {
                ComposerSlot(vm, composer, settings, live, conv, hero = false, onAutomation = onAutomation, onManageModes = { onSettings("Modes") },
                    onPrices = { onSettings("Model") }, onFocusChange = onFocusChange,
                    expanded = expanded, onBounds = onComposerBounds)
            }
        }
    }
}

/**
 * The existing 工作目录 picker: one implementation shared by the composer's slash command and the
 * sidebar's 工作区 entry. Folders inside DSH become the conversation's working directory; shared-storage
 * folders only grant an SAF root for file_* tools.
 */
@Composable
private fun rememberWorkingDirPicker(
    vm: ConversationController,
    workingDirectory: String?,
    home: java.io.File,
    toast: (Int) -> Unit,
): () -> Unit {
    val context = androidx.compose.ui.platform.LocalContext.current
    val applyFolder = { dir: java.io.File ->
        if (!dir.isDirectory || !dir.canRead()) toast(R.string.workdir_unreadable)
        else vm.setWorkingDirectory(dir.path) { ok -> if (!ok) toast(R.string.workdir_failed) }
    }
    val pickFolder = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        when (val picked = io.github.jackwener.dsh.core.platform.Workspace.pickedDir(context, uri)) {
            null -> toast(R.string.workdir_outside)
            is io.github.jackwener.dsh.core.platform.Workspace.PickedDir.Home -> applyFolder(picked.dir)
            // 共享存储：授予 SAF 根，供 file_* 工具使用；工作目录本身仍是 DSH 内。
            is io.github.jackwener.dsh.core.platform.Workspace.PickedDir.Shared -> {
                val store = io.github.jackwener.dsh.core.capability.tools.safRootsStore(context)
                val root = store.grant(uri, io.github.jackwener.dsh.core.capability.tools.SafSource.User, "working directory picker")
                toast(if (root == null) R.string.set_storage_failed else R.string.set_storage_added)
            }
        }
    }
    return {
        runCatching {
            pickFolder.launch(io.github.jackwener.dsh.core.platform.Workspace.pickerStart(context, workingDirectory))
        }.onFailure { toast(R.string.workspace_no_files_app) }
    }
}

/**
 * Cards are an inline header above the composer, never a replacement for it: unmounting the
 * BasicTextField on an incoming approval drops focus, caret and IME mid-typing. First non-null
 * still decides which card is shown (permission > approval > question > takeover).
 */
@Composable
fun ComposerSlot(vm: ConversationController, composer: ComposerState, settings: Settings, live: SessionLive, conv: Conversation, hero: Boolean,
                 onAutomation: (() -> Unit)? = null, showChips: Boolean = true, canSendEmpty: Boolean = false,
                 prepare: (String) -> String = { it }, onManageModes: (() -> Unit)? = null,
                 /** Bumped by a voice summon (assistant gesture, ball long-press): start listening. */
                 listenRequest: Int = 0,
                 /** 用量 → 设置价格 (#91): opens 设置 → 模型服务; null = not offered. */
                 onPrices: (() -> Unit)? = null,
                 onFocusChange: (Boolean) -> Unit = {},
                 onBounds: (Rect) -> Unit = {},
                 /** More settings appear only while the editor is active or holds a draft. */
                  expanded: Boolean = true) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val inputOwner = "composer@${System.identityHashCode(composer)}"
    // An unsent draft is input state even after focus leaves; observe Compose state directly so
    // programmatic text/attachment edits (voice, prefill, restored draft) count too.
    LaunchedEffect(composer) {
        snapshotFlow { Triple(composer.editor.text.toString(), composer.images.size, composer.files.size) }
            .collect { (text, images, files) ->
                io.github.jackwener.dsh.core.platform.DshUi.setDraft(inputOwner, text.isNotBlank() || images > 0 || files > 0)
            }
    }
    val modelChangePending by vm.modelChangePending.collectAsStateWithLifecycle()
    val model by vm.model.collectAsStateWithLifecycle()
    // Models only the engine's directory lists (a plugin's adapters): the composer's menu shows them read-only.
    val engineProviders by vm.engineModels.collectAsStateWithLifecycle()
    val pluginCommands by vm.pluginCommands.collectAsStateWithLifecycle()
    val remote by vm.remote.collectAsStateWithLifecycle()
    // 工作目录 (#76, #92): 只能是 DSH 内（app storage）的文件夹 —— 引擎是 Node 进程，按 POSIX 路径直读；
    // 共享存储改走 SAF（见 Settings → 存储访问），不能作为工作目录。
    val workingDirectory by vm.workingDirectory.collectAsStateWithLifecycle()
    val home = remember { io.github.jackwener.dsh.core.platform.Workspace.home(context) }
    val toast = { res: Int -> android.widget.Toast.makeText(context, res, android.widget.Toast.LENGTH_LONG).show() }
    val pickFolder = rememberWorkingDirPicker(vm, workingDirectory, home, toast)
    // F-02: read-only status facts are collected only when the user opens the picker.
    var statusOpen by remember { mutableStateOf(false) }
    var statusBundle by remember { mutableStateOf(StatusBundle()) }
    // Minimal default: unambiguous fields only; the rest stay behind "更多" until chosen.
    var statusFields by remember { mutableStateOf(setOf(
        StatusBundle.Field.TIME, StatusBundle.Field.FOREGROUND,
    )) }
    if (statusOpen) LaunchedEffect(statusOpen) {
        statusBundle = collectStatusBundle(context, vm.settings.value)
    }
    if (statusOpen) StatusPickerDialog(statusBundle, statusFields,
        onToggle = { f -> statusFields = if (f in statusFields) statusFields - f else statusFields + f },
        onDismiss = { statusOpen = false },
        onAttach = {
            val text = statusBundle.serialize(statusFields)
            if (text.isNotEmpty()) composer.text = listOf(text, composer.text).filter { it.isNotBlank() }.joinToString("\n\n")
            statusOpen = false
        })
    val send = { mode: io.github.jackwener.dsh.core.data.BusySend ->
        val text = prepare(composer.outgoingText(context))
        val images = composer.images.map { it.mime to it.base64 }
        val editing = composer.editing
        composer.clear()
        io.github.jackwener.dsh.core.platform.DshUi.clearInput(inputOwner)
        // 编辑 (#2): the edited message goes to a new version of the conversation.
        if (editing != null) vm.resend(editing.messageId, io.github.jackwener.dsh.core.session.ForkKind.Edit, text, images, editing.attachments)
        else vm.send(text, images, now = mode == io.github.jackwener.dsh.core.data.BusySend.Steer,
            stopFirst = mode == io.github.jackwener.dsh.core.data.BusySend.StopThenSend)
    }
    val voice = io.github.jackwener.dsh.feature.voice.rememberVoiceInput(composer) {
        // Attachments still loading: leave the spoken text in the draft for a manual send.
        if (composer.pending == 0 && !composer.isEmpty) send(settings.busySend)
    }
    // 用量 (#91): the conversation's tokens and estimated cost, in the "+" menu and its sheet.
    val usage by vm.usage.collectAsStateWithLifecycle()
    val sessionFrequency by vm.frequency.collectAsStateWithLifecycle()
    var usageOpen by remember { mutableStateOf(false) }
    if (usageOpen) {
        val subagents by vm.subagentStatus.collectAsStateWithLifecycle()
        UsageSheet(usage, settings, remote = remote != null, subagentStatus = subagents,
            frequency = sessionFrequency, onPrices = onPrices, onDismiss = { usageOpen = false })
    }
    val cardShown = live.takeover != null || live.permission != null || live.approval != null || live.question != null
    var composerFocused by remember { mutableStateOf(false) }
    // A card arriving mid-draft must not collapse the editor or dismiss the IME.
    val editorExpanded = expanded || composerFocused || !composer.isEmpty || cardShown
    DisposableEffect(inputOwner) { onDispose { io.github.jackwener.dsh.core.platform.DshUi.clearInput(inputOwner) } }
    // A summon can land just before the panel switches to its recent session (a new composer, so a new
    // VoiceInput): a request taken in the last moment is replayed on the new one.
    var handled by remember { mutableIntStateOf(0) }
    var handledAt by remember { mutableLongStateOf(0L) }
    LaunchedEffect(listenRequest, voice) {
        val now = android.os.SystemClock.uptimeMillis()
        val replay = listenRequest == handled && listenRequest > 0 && now - handledAt < 1500
        if ((listenRequest > handled || replay) && !cardShown) { if (!replay) handledAt = now; handled = listenRequest; voice.start() }
    }
    // Queued messages the run never sent (stopped / failed) come back into the composer.
    LaunchedEffect(live.sessionId, live.restoredDraft) {
        val draft = live.restoredDraft ?: return@LaunchedEffect
        composer.text = listOf(draft, composer.text).filter { it.isNotBlank() }.joinToString("\n\n")
        vm.consumeRestoredDraft()
    }
    Box(Modifier.fillMaxWidth().onGloballyPositioned { onBounds(it.boundsInWindow()) }) {
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            when {
                live.takeover != null -> TakeoverCard(live.takeover) { vm.answerTakeover(live.takeover.requestKey, it) }
                live.permission != null -> PermissionCard(live.permission,
                    onAnswer = { vm.answerPermission(live.permission.requestKey, it) },
                    onStorageGrant = { key, scope, uri -> vm.answerStorageGrant(key, scope, uri) })
                live.approval != null -> ApprovalCard(live.approval, { vm.approve(live.approval, it) }, plain = settings.plainApprovals,
                    onTrustTurn = { vm.clearUntrusted(live.approval.sessionId) },
                    onTrustScreenTarget = { vm.trustScreenTarget(live.approval.sessionId, it) })
                live.question != null -> QuestionCard(live.question, onSubmit = { vm.answer(live.question, it) }, onSkip = { vm.skipQuestion(live.question) })
            }
            Composer(
            composer, live.running, live.preset, vm::setPreset, model.choice, settings.providers,
            fullCapability = live.fullCapabilityOverride, defaultFullCapability = settings.defaultFullCapability,
            onFullCapability = vm::setFullCapability,
            engineProviders = engineProviders, onRefreshModels = vm::refreshEngineModels,
            effort = model.effort, onModel = vm::setModel, onEffort = vm::setEffort, contextTokens = conv.contextTokens,
            onSend = { voice.cancel(); send(settings.busySend) },
            onStop = { vm.stop() },
            held = live.held, onHold = { vm.hold() }, onResume = { vm.resume() },
            busySend = settings.busySend,
            onSendWith = { voice.cancel(); send(it) },
            onFocusChange = { focused ->
                composerFocused = focused
                io.github.jackwener.dsh.core.platform.DshUi.setUserTyping(focused, inputOwner)
                onFocusChange(focused)
            },
            expanded = editorExpanded,
            reasoning = model.reasoning(settings.reasoningCatalog), reasoningChoice = model.reasoningChoice, onReasoning = vm::setReasoning,
            // #53: this conversation's own model is gone; the next message runs on the default.
            modelNotice = live.model?.takeIf { model.fellBack }?.let { stringResource(R.string.session_model_gone, modelLabel(it.model), model.choice.label) },
            hero = hero,
            actions = ComposerActions(
                onNewSession = if (conv.isEmpty) null else ({ vm.newSession() }),
                onTrajectory = if (conv.isEmpty) null else ({ vm.view.value = SessionView.Trajectory }),
            onUsage = if (usage.usage.isEmpty) null else ({ usageOpen = true }),
            usageSummary = if (usage.usage.isEmpty) null else usageSummary(usage),
            autoTranslate = settings.autoTranslateThinking,
            onAutoTranslate = { vm.setAutoTranslateThinking(!settings.autoTranslateThinking) },
                onAutomation = onAutomation,
                onStatusBundle = if (remote == null) ({ statusOpen = true }) else null,
                // The folder picker browses this phone; a remote conversation starts in its host's directory (#51).
                onWorkingDirectory = if (remote != null) null else pickFolder,
                workingDirectory = workingDirectory?.takeIf { remote == null }?.let { io.github.jackwener.dsh.core.platform.Workspace.displayPath(home.path, it) },
            ),
            showChips = showChips,
            canSendEmpty = canSendEmpty,
            // A computer's dsh has no android/ext (#51): its plugins' commands are not listed here.
            pluginCommands = if (remote == null) pluginCommands else emptyList(),
                            onSlash = vm::refreshPluginCommands,
                            modelChangePending = modelChangePending,
            // A computer's dsh (#51) has no session modes (plugin-mode is the phone engine's).
            mode = if (remote == null) settings.mode(live.modeId) else null,
            modes = settings.allModes,
            modeLocked = !live.modeChangeable,
            onMode = vm::setMode,
            onManageModes = onManageModes,
            voice = voice,
            remoteLabel = remote?.label,
        )
        }
    }
}
