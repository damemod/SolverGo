package io.github.jackwener.dsh.feature.conversation

import android.content.Context
import android.content.Intent
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import android.graphics.BitmapFactory
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import io.github.jackwener.dsh.core.capability.AgentScreen
import io.github.jackwener.dsh.core.data.Effort
import io.github.jackwener.dsh.core.data.SearchHit
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.data.Settings
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.engine.EngineState
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.provider.EngineCatalog
import io.github.jackwener.dsh.core.session.ApprovalOutcome
import io.github.jackwener.dsh.core.session.Conversation
import io.github.jackwener.dsh.core.session.PendingApproval
import io.github.jackwener.dsh.core.session.PendingQuestion
import io.github.jackwener.dsh.core.session.Projector
import io.github.jackwener.dsh.core.session.ResolvedModel
import io.github.jackwener.dsh.core.session.SessionModels
import io.github.jackwener.dsh.core.session.RowStatus
import io.github.jackwener.dsh.core.session.SessionLive
import io.github.jackwener.dsh.core.session.SessionCost
import io.github.jackwener.dsh.core.session.SessionStore
import io.github.jackwener.dsh.core.session.SessionMarkdown
import io.github.jackwener.dsh.R
import java.io.File
import io.github.jackwener.dsh.core.session.UsageMeter
import io.github.jackwener.dsh.core.session.TakeoverAnswer
import io.github.jackwener.dsh.core.session.Trajectory
import io.github.jackwener.dsh.core.session.TurnError
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.flow.first
import io.github.jackwener.dsh.core.remote.RemoteEngines
import io.github.jackwener.dsh.core.remote.RemoteHost
import io.github.jackwener.dsh.core.remote.RemoteHostStore
import io.github.jackwener.dsh.core.remote.RemoteState
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

/** One decoded agent-screen frame; [stamp] lets the UI skip recomposition when pixels did not change. */
data class AgentFrame(val bitmap: ImageBitmap, val stamp: Int)

/** Durable log projection key; live stream deltas attach in O(1) without re-projecting the log. */
private data class LiveProjectionKey(val sessionId: String, val events: Int, val running: Boolean)

/** Which representation of the session the top-bar toggle shows. */
enum class SessionView { Chat, Trajectory }

/**
 * One conversation: live state, its projections (conversation + trajectory, both derived from
 * the same event log), and every action the composer slot can take. Shared by the home screen
 * and the quick panel.
 */
@OptIn(ExperimentalCoroutinesApi::class)
open class ConversationController(
    protected val store: SessionStore,
    private val engine: EngineManager,
    private val settingsRepo: SettingsRepository,
    protected val remoteHosts: RemoteHostStore,
    protected val remotes: RemoteEngines,
) : ViewModel() {
    private val sessionId = MutableStateFlow(store.newSessionId())
    val id: String get() = sessionId.value
    val currentId: StateFlow<String> = sessionId

    val engineState: StateFlow<EngineState> = engine.state
    val settings: StateFlow<Settings> = settingsRepo.settings.stateIn(viewModelScope, SharingStarted.Eagerly, Settings())

    val live: StateFlow<SessionLive> = sessionId.flatMapLatest { id -> flow { emitAll(store.state(id)) } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, SessionLive(sessionId.value))

    /** Live sidebar status per session, shared by the home drawer and the quick panel. */
    val rowStatus: StateFlow<Map<String, RowStatus>> = store.status

    /** This conversation's subagents, keyed by their path below it and ordered by id. */
    val subagentStatus: StateFlow<Map<String, RowStatus>> =
        combine(currentId, store.status) { id, all -> subagentStatusFor(id, all) }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyMap())

    /**
     * The conversation's model (#53): its own, or the settings default (a new conversation, rows from
     * before #53); [ResolvedModel.fellBack] when its own is no longer available. The composer's chip
     * shows and changes this, never the default. The engine's directory is part of it: a route a plugin
     * registered in the engine is a model like any other (EngineCatalog).
     */
    val model: StateFlow<ResolvedModel> = combine(live, settings, engine.catalogFlow) { l, st, c ->
        SessionModels.resolve(l.model, st, EngineCatalog.effective(c, st.engineCatalog))
    }.stateIn(viewModelScope, SharingStarted.Eagerly, SessionModels.resolve(null, Settings()))

    /**
     * The models the engine's directory lists that the app does not render from its own settings (a plugin's
     * adapters, `android/models/list`): the composer's model menu shows them, read-only, under the names the
     * engine reports. The DeepSeek routes and the app's own providers are left out so nothing is listed twice.
     */
    val engineModels: StateFlow<List<EngineCatalog.EngineProvider>> = combine(engine.catalogFlow, settings) { c, st ->
        EngineCatalog.effective(c, st.engineCatalog).providers.filter { p ->
            p.models.isNotEmpty() && p.id !in EngineManager.DEEPSEEK_ROUTES && st.providers.none { it.id == p.id }
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * A model / effort change of a running conversation reaches its next model request (the engine
     * switches the route between steps); the composer says so while it runs.
     */
    val modelChangePending: StateFlow<Boolean> = live.map { it.running }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val conversation: StateFlow<Conversation> = live
        .distinctUntilChangedBy { LiveProjectionKey(it.sessionId, it.events.size, it.running) }
        .conflate()
        .map { Projector.conversation(it.events, it.running) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, Conversation())

    /** Isolated stream preview: deltas never emit [live] or re-project the durable log. */
    val liveDraft: StateFlow<io.github.jackwener.dsh.core.session.LiveDraft?> = currentId
        .flatMapLatest { id -> store.liveDraft(id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** Remote mode (#51): the computer this conversation runs on and its link, or null (this phone). */
    val remote: StateFlow<RemoteView?> = combine(live.map { it.hostId }.distinctUntilChanged(), remoteHosts.hosts, remotes.states) { hostId, hosts, states ->
        hostId?.let { id -> RemoteView(id, hosts.firstOrNull { it.id == id }, states[id] ?: RemoteState.Idle) }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /** The shown conversation among its forks (#2): the line above its messages. */
    val lineage: StateFlow<io.github.jackwener.dsh.core.session.Lineage> = sessionId.flatMapLatest { id -> store.lineage(id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, io.github.jackwener.dsh.core.session.Lineage())

    /** active scope grants of this conversation (授权列表); re-read on every grant change. */
    val grants: StateFlow<List<io.github.jackwener.dsh.core.session.ScopeGrants.Grant>> =
        combine(sessionId, store.grantsRevision) { id, _ -> store.activeGrants(id) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** task-scoped grants of this conversation (本任务内授权); they die with the turn. */
    val intentGrants: StateFlow<List<io.github.jackwener.dsh.core.session.IntentGrants.Grant>> =
        combine(sessionId, store.grantsRevision) { id, _ -> store.activeIntentGrants(id) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun revokeGrant(scope: io.github.jackwener.dsh.core.session.ScopeKey) = store.revokeGrant(sessionId.value, scope)
    fun revokeIntentGrant(id: String) = store.revokeIntentGrant(sessionId.value, id)
    fun revokeAllGrants() = store.revokeAllGrants(sessionId.value)

    val view = MutableStateFlow(SessionView.Chat)
    /** Trajectory record to scroll to and inspect (set by a tool row's 查看 pill). */
    val focusRecord = MutableStateFlow<String?>(null)

    val trajectory: StateFlow<Trajectory?> = combine(view, live.distinctUntilChangedBy { Triple(it.sessionId, it.events.size, it.running) }) { v, l -> v to l }
        .conflate()
        .flatMapLatest { (v, l) ->
            if (v != SessionView.Trajectory) flowOf<Trajectory?>(null)
            else flow<Trajectory?> { emit(Projector.trajectory(l.events, store.childEvents(l.sessionId), l.running)) }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    /**
     * The conversation's token usage, its subagents included, and the estimated cost at the prices in
     * 设置 → 模型服务 (#91). From the logged usage only (no request); follows the log as turns run.
     */
    val usage: StateFlow<SessionCost> = combine(live.distinctUntilChangedBy { Triple(it.sessionId, it.events.size, it.running) }, settings) { l, st -> l to st }
        .conflate()
        .map { (l, st) ->
            val usage = UsageMeter.session(l.events, if (l.events.isEmpty()) emptyList() else store.subagentEvents(l.sessionId))
            SessionCost.of(usage) { SessionCost.priceOf(it, st, remote = l.hostId != null) }
        }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SessionCost())

    /** F-34: command frequency for the open conversation (same aggregator as the global card). */
    val frequency: StateFlow<io.github.jackwener.dsh.core.session.FrequencySummary> = live
        .distinctUntilChangedBy { Triple(it.sessionId, it.events.size, it.running) }
        .conflate()
        .map { io.github.jackwener.dsh.core.session.CommandFrequency.summarize(it.events) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000),
            io.github.jackwener.dsh.core.session.FrequencySummary(0, 0, emptyList()))

    init {
        store.setViewing(this, id)
        // The conversation shown here was deleted (here, in the app's drawer while the quick panel shows it, …):
        // a new one, never a message under the deleted id (#57; the engine still has that session).
        viewModelScope.launch { store.deleted.collect { if (it == sessionId.value) newSession() } }
    }

    open fun open(id: String) {
        sessionId.value = id
        view.value = SessionView.Chat
        store.setViewing(this, id)
    }

    open fun newSession() {
        sessionId.value = store.newSessionId()
        view.value = SessionView.Chat
        store.setViewing(this, sessionId.value)
    }

    /** The session's preset is the store's own; [live] can still be the previous session's right after open/newSession. */
    fun send(text: String, images: List<Pair<String, String>> = emptyList(), now: Boolean = false,
             stopFirst: Boolean = false) = viewModelScope.launch {
        store.send(sessionId.value, text, images, now = now, stopFirst = stopFirst)
    }

    /** The composer took [SessionLive.restoredDraft] (queued messages handed back after a stop or failure). */
    fun consumeRestoredDraft() = store.consumeRestoredDraft(sessionId.value)

    fun stop() = viewModelScope.launch { store.stop(sessionId.value) }
    /** 暂停/持有：结束当前回合但保留部分输出，进入 Held 态，等「继续」。 */
    fun hold() = viewModelScope.launch { store.hold(sessionId.value) }
    /** 继续被持有的会话（保留部分输出重开回合）。 */
    fun resume() = viewModelScope.launch { store.resume(sessionId.value) }
    /** Ends the link to this conversation's computer (its runs stop); the next message connects again. */
    fun disconnectRemote() = viewModelScope.launch { remote.value?.let { store.stop(sessionId.value); remotes.reset(it.hostId) } }
    /**
     * 编辑 / 重试 (#2): a new version of the conversation from before message [messageId], which sends [text]
     * ([kept]: the original's attachments, [images]: new ones). It is shown at once; the source again if the fork fails.
     */
    fun resend(messageId: String, kind: io.github.jackwener.dsh.core.session.ForkKind, text: String, images: List<Pair<String, String>>,
               kept: List<kotlinx.serialization.json.JsonObject>) = viewModelScope.launch { store.resend(sessionId.value, messageId, kind, text, images, kept, ::open) }
    /** 从这里分叉 (#2): a new conversation up to the end of a turn (before [nextMessageId]; null: all of it). */
    fun fork(nextMessageId: String?) = viewModelScope.launch { store.fork(sessionId.value, nextMessageId, ::open) }
    fun retry(e: TurnError) = viewModelScope.launch { store.retry(sessionId.value, e) }
    /** 继续 on a turn's end card (work remains). */
    fun continueTask() = viewModelScope.launch { store.continueTask(sessionId.value) }

    /**
     * What result cards may do in [sessionId]'s conversation (docs/RESULT-CARDS.md §3). [ask] fills the composer,
     * [openAutomation] shows the automation page (null where there is none).
     */
    fun cardHost(sessionId: String, remote: Boolean, ask: (String) -> Unit, openAutomation: (() -> Unit)?) = io.github.jackwener.dsh.feature.conversation.cards.CardHost(
        sessionId, remote, ask, openAutomation,
        canUndo = { callId -> store.canUndo(sessionId, callId) },
        undo = { callId -> store.undoCard(sessionId, callId) },
    )
    fun approve(a: PendingApproval, outcome: ApprovalOutcome) = store.answerApproval(a.requestKey, outcome)
    /** Explicitly trusts the external content read this turn, restoring delegation without changing the gate. */
    fun clearUntrusted(sessionId: String) = store.clearUntrusted(sessionId)
    fun trustScreenTarget(sessionId: String, key: String) = store.trustScreenTarget(sessionId, key)
    fun revokeScreenTarget(sessionId: String, key: String) = store.revokeScreenTarget(sessionId, key)
    fun trustedScreenTargets(sessionId: String): Map<String, Long> = store.trustedScreenTargets(sessionId)
    fun answer(q: PendingQuestion, answers: Map<String, Pair<List<String>, String?>>) = store.answerQuestion(q.requestKey, answers)
    fun skipQuestion(q: PendingQuestion) = store.answerQuestion(q.requestKey, q.questions.associate { it.id to (emptyList<String>() to null) })
    fun answerPermission(requestKey: String, granted: Boolean) = store.answerPermission(requestKey, granted)
    /** User-ratified exact calls shown in the grants sheet, with one-tap revoke. */
    val approvedCalls get() = store.approvedCalls
    fun revokeApprovedCall(call: io.github.jackwener.dsh.core.session.ApprovedCall) = store.revokeApprovedCall(call)
    fun setExperienceEnabled(on: Boolean) = viewModelScope.launch { settingsRepo.setExperienceEnabled(on) }
    fun setDrawerStop(ordinal: Int) = viewModelScope.launch { settingsRepo.setDrawerStop(ordinal) }
    /** SAF 三档授权卡：用户选中的 scope + 系统目录选择器返回的 uri（null=拒绝/取消）。 */
    fun answerStorageGrant(requestKey: String, scope: io.github.jackwener.dsh.core.capability.tools.SafScope?, uri: android.net.Uri?) =
        store.answerStorageGrant(requestKey, scope, uri)
    fun answerTakeover(requestKey: String, answer: TakeoverAnswer) = store.answerTakeover(requestKey, answer)
    fun removeQueued(id: String) = store.removeQueued(sessionId.value, id)
    fun sendQueuedNow(id: String) = viewModelScope.launch { store.sendQueuedNow(sessionId.value, id) }
    fun setPreset(p: PermissionPreset) = viewModelScope.launch { store.setPreset(sessionId.value, p) }
    fun setFullCapability(on: Boolean?) = viewModelScope.launch { store.setFullCapability(sessionId.value, on) }
    /** Only before the conversation's first message; the store refuses it afterwards. */
    fun setMode(modeId: String) = viewModelScope.launch { store.setMode(sessionId.value, modeId) }
    /** This conversation's model ([provider] "" = DeepSeek); the default (设置 → 模型服务) stays as it is. */
    fun setModel(provider: String, m: String) = viewModelScope.launch {
        store.setModel(sessionId.value, SessionModels.pick(model.value.selection, provider, m, settings.value))
    }
    /** The composer's model menu opened: ask the engine for its current directory (a plugin's models change daily). */
    fun refreshEngineModels() = engine.refreshModels()
    /** Third-party plugins' "/" commands for the composer (#100). */
    val pluginCommands: StateFlow<List<io.github.jackwener.dsh.core.extensions.PluginCommand>> get() = store.pluginCommands
    fun refreshPluginCommands() = store.refreshPluginCommands()

    /** #15: automatic translation of expanded thinking, toggled from the conversation's "+" menu. */
    fun setAutoTranslateThinking(on: Boolean) = viewModelScope.launch { settingsRepo.setAutoTranslateThinking(on) }

    /** This conversation's DeepSeek 推理等级. */
    fun setEffort(e: Effort) = viewModelScope.launch {
        val cur = model.value.selection
        if (cur.isDeepSeek) store.setModel(sessionId.value, cur.copy(effort = e.id))
    }
    /** 推理强度 of this conversation's third-party model ([level] null = its default). */
    fun setReasoning(level: String?) = viewModelScope.launch {
        val cur = model.value.selection
        if (!cur.isDeepSeek) store.setModel(sessionId.value, cur.copy(effort = level))
    }

    /** The screen is in front again: its session counts as seen (unread dot, notification). */
    fun markSeen() = store.setViewing(this, id)

    fun inspect(callId: String) { view.value = SessionView.Trajectory; focusRecord.value = "k$callId" }

    /** The conversation's working directory (#76): chosen for its first message, else its own; null = home. */
    val workingDirectory: StateFlow<String?> = combine(currentId, conversation, store.pendingWorkingDirectories) { id, c, p -> p[id] ?: c.cwd }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    fun setWorkingDirectory(path: String, onDone: (Boolean) -> Unit) = viewModelScope.launch { onDone(store.setWorkingDirectory(sessionId.value, path).isSuccess) }

    override fun onCleared() { store.setViewing(this, null) }
}

@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel @Inject constructor(
    store: SessionStore,
    engine: EngineManager,
    settings: SettingsRepository,
    private val agentScreen: AgentScreen,
    remoteHosts: RemoteHostStore,
    remotes: RemoteEngines,
    extensions: io.github.jackwener.dsh.core.extensions.ExtensionsRepository,
    memory: io.github.jackwener.dsh.core.data.MemoryStore,
) : ConversationController(store, engine, settings, remoteHosts, remotes) {
    /** User-created task macros, offered as quick-fill chips on the new-session hero. */
    val macros: StateFlow<List<io.github.jackwener.dsh.core.data.TaskMacro>> = memory.macros
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    /** Plugin panels offered in the drawer (#103: entry `sidebar`). */
    val panelPages: StateFlow<List<io.github.jackwener.dsh.core.extensions.PanelPage>> = extensions.panels.pages
        .map { pages -> pages.filter { it.entry == io.github.jackwener.dsh.core.extensions.PanelPage.ENTRY_SIDEBAR } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    /** The workspace the drawer lists and new conversations run in (#51): null = this phone, else a remote host id. */
    val workspace: StateFlow<String?> = remoteHosts.workspace.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val hosts: StateFlow<List<RemoteHost>> = remoteHosts.hosts.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val remoteStates: StateFlow<Map<String, RemoteState>> = remotes.states

    init {
        viewModelScope.launch {
            remoteHosts.workspace.collect { ws ->
                val cur = live.value
                if (!cur.exists && !cur.running && cur.events.isEmpty() && cur.hostId != ws) store.setHost(cur.sessionId, ws)
            }
        }
    }

    override fun open(id: String) {
        _jump.value = null
        super.open(id)
    }

    override fun newSession() {
        _jump.value = null
        super.newSession()
        val id = this.id
        viewModelScope.launch { store.setHost(id, remoteHosts.workspace.first()) }
    }

    /** Switches the workspace; the screen moves to a new conversation there. */
    fun setWorkspace(hostId: String?) = viewModelScope.launch {
        if (hostId == workspace.value) return@launch
        remoteHosts.setWorkspace(hostId)
        newSession()
    }

    /** The open conversation's agent display (live preview), or null. */
    val agentDisplay: StateFlow<Int?> = combine(currentId, agentScreen.displays) { id, m -> m[id] }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** The live agent display to show when our app is foreground: the current conversation first, else any. */
    val visibleAgentDisplay: StateFlow<Pair<String, Int>?> = combine(currentId, agentScreen.displays) { id, m ->
        m[id]?.let { id to it } ?: m.entries.firstOrNull()?.let { it.key to it.value }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** One preview frame of the agent screen, [maxWidth] px wide; null when there is none. */
    suspend fun agentFrame(displayId: Int, maxWidth: Int): AgentFrame? = agentScreen.frame(displayId, maxWidth)?.let { jpeg ->
        withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(jpeg, 0, jpeg.size)?.asImageBitmap() }
            ?.let { AgentFrame(it, jpeg.contentHashCode()) }
    }

    /** 我来接管: the agent screen's app moves to the user's screen; the agent stops acting there until the user writes. */
    fun takeOverAgentScreen(sessionId: String = id, onDone: (Boolean) -> Unit) =
        viewModelScope.launch { onDone(agentScreen.handToUser(sessionId, byUser = true) != null) }
    /** Explicit close: release the conversation's background display and unmute its apps. */
    fun closeAgentScreen(onDone: () -> Unit = {}) = viewModelScope.launch { agentScreen.release(id); onDone() }

    /** The workspace's conversations (#51): this phone's, or one computer's. */
    val sessions: StateFlow<List<SessionEntity>> = combine(store.conversations, remoteHosts.workspace) { rows, ws -> rows.filter { it.hostId == ws } }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** A1 drawer search: a blank query means no body search; otherwise the matching session ids. */
    val searchQuery = MutableStateFlow("")
    /** Hits grouped by session (first hit per session is the drawer snippet); null = not searched. */
    val searchHits: StateFlow<Map<String, List<SearchHit>>?> = searchQuery
        .debounce(200)
        .distinctUntilChanged()
        .flatMapLatest { q ->
            flow<Map<String, List<SearchHit>>?> {
                emit(if (q.isBlank()) null else store.search(q).groupBy { it.sessionId })
            }.catch { emit(emptyMap()) } // a failed DB read must not kill search for later queries
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)
    fun onSearchQuery(q: String) { searchQuery.value = q }

    /**
     * A1 jump: [sessionId]'s matching event seq, consumed once by ChatStream after it scrolls to
     * that turn. Opening a hit calls [openHit]; [newSession] and a plain [open] clear any pending jump.
     */
    private val _jump = MutableStateFlow<Pair<String, Long>?>(null)
    val jump: StateFlow<Pair<String, Long>?> = _jump
    fun openHit(sessionId: String, seq: Long) { open(sessionId); _jump.value = sessionId to seq }
    /** Open a session and scroll to the turn active at [time] (audit-to-trajectory jumps); time <= 0 opens normally. */
    fun openAt(sessionId: String, time: Long) {
        if (time <= 0L) { open(sessionId); return }
        viewModelScope.launch {
            val live = store.state(sessionId).first()
            val seq = io.github.jackwener.dsh.core.session.Projector.conversation(live.events, live.running).turnSeqAt(time)
            if (seq != null) openHit(sessionId, seq) else open(sessionId)
        }
    }
    fun consumeJump(sessionId: String) { if (_jump.value?.first == sessionId) _jump.value = null }

    /** Text to drop into the composer (e.g. "新建" on the automation screen). */
    val prefill = MutableStateFlow<String?>(null)

    fun newSession(prefillText: String?) { newSession(); prefill.value = prefillText }

    fun rename(id: String, title: String) = viewModelScope.launch { store.renameByUser(id, title) }
    fun pin(id: String, pinned: Boolean) = viewModelScope.launch { store.setPinned(id, pinned) }
    fun mute(id: String, muted: Boolean) = viewModelScope.launch { store.setMuted(id, muted) }
    fun archive(id: String, archived: Boolean) = viewModelScope.launch {
        store.setArchived(id, archived)
        if (archived && id == this@HomeViewModel.id) newSession()
    }
    fun delete(id: String) = viewModelScope.launch {
        store.delete(id)
        if (id == this@HomeViewModel.id) newSession()
    }

    /** Exports one session as Markdown and opens the system share sheet (M6). */
    fun exportSession(id: String, context: Context) = viewModelScope.launch {
        val markdown = store.exportMarkdown(id) ?: return@launch
        val title = sessions.value.firstOrNull { it.id == id }?.title?.takeIf { it.isNotBlank() } ?: "session"
        val file = withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "session-exports").apply { mkdirs() }
            File(dir, SessionMarkdown.fileName(title)).apply { writeText(markdown) }
        }
        runCatching {
            val uri = androidx.core.content.FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            val send = Intent(Intent.ACTION_SEND).apply {
                type = "text/markdown"
                putExtra(Intent.EXTRA_STREAM, uri)
                putExtra(Intent.EXTRA_SUBJECT, title)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(send, context.getString(R.string.export_session)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            android.widget.Toast.makeText(context, R.string.export_session_failed, android.widget.Toast.LENGTH_SHORT).show()
        }
    }
}

@HiltViewModel
class QuickViewModel @Inject constructor(
    store: SessionStore,
    engine: EngineManager,
    settings: SettingsRepository,
    @ApplicationContext val context: Context,
    remoteHosts: RemoteHostStore,
    remotes: RemoteEngines,
) : ConversationController(store, engine, settings, remoteHosts, remotes)

/** The computer a remote conversation runs on (#51): [host] null once its entry was deleted. */
data class RemoteView(val hostId: String, val host: RemoteHost?, val state: RemoteState) {
    /** The composer's model label: host · model. */
    val label: String get() = listOfNotNull(host?.name, host?.model).joinToString(" · ")
}
