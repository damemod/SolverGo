package io.github.jackwener.dsh.core.session

import android.content.Context
import android.os.Environment
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.CapabilityHub
import io.github.jackwener.dsh.core.capability.Card
import io.github.jackwener.dsh.core.capability.Cards
import io.github.jackwener.dsh.core.capability.UndoLedger
import io.github.jackwener.dsh.core.capability.ShotStore
import io.github.jackwener.dsh.core.data.EventEntity
import io.github.jackwener.dsh.core.data.MemoryLogic
import io.github.jackwener.dsh.core.data.MemoryStore
import io.github.jackwener.dsh.core.data.RuleDao
import io.github.jackwener.dsh.core.data.SearchHit
import io.github.jackwener.dsh.core.data.SessionDao
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.data.SettingsRepository
import io.github.jackwener.dsh.core.data.UsageDao
import io.github.jackwener.dsh.core.data.UsageEntity
import io.github.jackwener.dsh.core.engine.EngineBackgroundStartException
import io.github.jackwener.dsh.core.engine.EngineManager
import io.github.jackwener.dsh.core.engine.EngineState
import io.github.jackwener.dsh.core.engine.JsonRpcPeer
import io.github.jackwener.dsh.core.engine.TurnWakeLock
import io.github.jackwener.dsh.core.feedback.Feedback
import io.github.jackwener.dsh.core.engine.EngineStartException
import io.github.jackwener.dsh.core.engine.JsonRpcException
import io.github.jackwener.dsh.core.engine.NoCredentialsException
import io.github.jackwener.dsh.core.extensions.PluginCommand
import io.github.jackwener.dsh.core.engine.RpcJson
import io.github.jackwener.dsh.core.engine.SdkEngine
import io.github.jackwener.dsh.core.remote.RemoteEngine
import io.github.jackwener.dsh.core.remote.RemoteEngines
import io.github.jackwener.dsh.core.remote.RemoteErrors
import io.github.jackwener.dsh.core.remote.RemoteException
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.Risk
import io.github.jackwener.dsh.core.model.RuleSpec
import io.github.jackwener.dsh.core.model.ruleIdOfSession
import io.github.jackwener.dsh.core.platform.AppVisibility
import io.github.jackwener.dsh.core.platform.Connectivity
import io.github.jackwener.dsh.core.platform.DeferredRuns
import io.github.jackwener.dsh.core.platform.Notifications
import io.github.jackwener.dsh.core.platform.Workspace
import io.github.jackwener.dsh.core.search.SearchIndex
import io.github.jackwener.dsh.core.platform.adb.LocalAdb
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import javax.inject.Singleton

sealed interface ApprovalOutcome {
    data object AllowOnce : ApprovalOutcome
    data object AllowSession : ApprovalOutcome
    /** "This kind of operation, for this task": a task-scoped bundle, dies with the turn ([IntentGrants]). */
    data object IntentGrant : ApprovalOutcome
    data object Reject : ApprovalOutcome
    /** Rejection with a small canonical reason code kept only as local metadata. */
    data class RejectReason(val code: String) : ApprovalOutcome
    /** This exact call was ratified once, so future identical calls skip the card. */
    data object RatifyAndAllowOnce : ApprovalOutcome
    /** F-19: user checked specific rows of a `file_move` plan; only those rows may execute. */
    data class SelectedPlan(val selected: Set<Int>) : ApprovalOutcome
}

/** The engine refused a conversation's model route (`android/session/model`, #53). */
class SessionModelRefused(val label: String, message: String, cause: Throwable) : Exception(message, cause)

/**
 * Sessions: sends prompts, persists every `session.event` (plus app-local error/stop records) as
 * the single log both the conversation and trajectory views project from, keeps the app-side
 * message queue, and answers dsh's server requests (approvals, user questions) and the
 * capability layer's just-in-time permission requests.
 */
@Singleton
class SessionStore @Inject constructor(
    @ApplicationContext private val context: Context,
    private val engine: EngineManager,
    private val dao: SessionDao,
    private val rules: RuleDao,
    private val usage: UsageDao,
    private val settings: SettingsRepository,
    private val capabilities: CapabilityHub,
    private val wakeLock: TurnWakeLock,
    /** `android.ext.*` notifications (plugin progress / changes / notices) go to 设置 → 扩展. */
    private val extensions: dagger.Lazy<io.github.jackwener.dsh.core.extensions.ExtensionsRepository>,
    /** Remote mode (#51): conversations of a host run on that computer's dsh, everything else on [engine]. */
    private val remotes: RemoteEngines,
    /** P1-1 "会话结束即关": turn-end cleanup of the shared adbd. Lazy to avoid an init-time cycle. */
    private val localAdb: dagger.Lazy<LocalAdb>,
    /** SAF JIT 授权卡：Lazy 避免 SessionStore→CapabilityHub→FileTools→SafRootsStore 初始化环。 */
    private val safRootsStore: dagger.Lazy<io.github.jackwener.dsh.core.capability.tools.SafRootsStore>,
    /** How to put back what a Change card's call changed (docs/RESULT-CARDS.md §3). */
    private val undo: UndoLedger,
    /** On-device user memory: frozen into the first prompt of a local conversation. */
    private val memory: MemoryStore,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default + CoroutineExceptionHandler { _, e -> android.util.Log.e(TAG, "session task crashed", e) })
    private val states = ConcurrentHashMap<String, MutableStateFlow<SessionLive>>()
    private val _viewing = MutableStateFlow<String?>(null)
    /** Most recently viewed session id, for session-scoped previews and diagnostics. */
    val viewing: StateFlow<String?> = _viewing.asStateFlow()
    /** Transient live stream preview, kept out of SessionLive so a delta never re-projects the whole log. */
    private val liveDrafts = ConcurrentHashMap<String, MutableStateFlow<LiveDraft?>>()
    private fun draftOf(sessionId: String): MutableStateFlow<LiveDraft?> = liveDrafts.computeIfAbsent(sessionId) { MutableStateFlow(null) }
    fun liveDraft(sessionId: String): StateFlow<LiveDraft?> = draftOf(sessionId).asStateFlow()
    private fun clearDraft(sessionId: String) { draftOf(sessionId).value = null }
    private val loadLock = Mutex()
    private val approvals = ConcurrentHashMap<String, CompletableDeferred<ApprovalOutcome>>()
    /** Ratification candidates for cards currently awaiting a decision, keyed by requestKey. */
    private val ratifyCandidates = ConcurrentHashMap<String, ApprovedCall>()
    /** Arrival-time context of a live card; a rejection suspends the rule in THAT foreground app. */
    private data class RatifyPending(val ctx: ApprovalContext, val foreground: String?, val reason: String?)
    private val ratifyPending = ConcurrentHashMap<String, RatifyPending>()
    /**
     * Binding for notification quick-answer buttons: the approver saw the preview while [foreground]
     * owned the screen. A stale answer after the foreground changed or after the TTL expired is
     * refused; in-app card answers do not use this map because the card carries the full scope.
     */
    private data class QuickAnswerBinding(val foreground: String?, val issuedAt: Long)
    private val quickAnswerBindings = ConcurrentHashMap<String, QuickAnswerBinding>()
    private fun clearRatify(key: String) {
        ratifyCandidates.remove(key)
        ratifyPending.remove(key)
    }
    /** User-ratified exact calls; exposed for the grants sheet (one-tap revoke). */
    private val _approvedCalls = MutableStateFlow<List<ApprovedCall>>(emptyList())
    val approvedCalls: StateFlow<List<ApprovedCall>> get() = _approvedCalls
    /** Foreground app at decision time; binding exact calls to it prevents "same args, different app" jumps. */
    private fun foregroundOf(): String? = io.github.jackwener.dsh.service.DshAccessibilityService.foregroundPackage.value?.takeIf { it.isNotBlank() }
    /** F-2 / G-1: allowed-once 并发消费状态机；判定与 deferred 兑现分离，见 [ApprovalUnitTable]。 */
    private val approvalUnits = ApprovalUnitTable()
    private val questions = ConcurrentHashMap<String, CompletableDeferred<JsonElement>>()
    private val permissions = ConcurrentHashMap<String, CompletableDeferred<Boolean>>()
    /** SAF JIT 授权卡：会话被拒路径 → 用户选中的 scope（null=拒绝）。与 permissions 分离，回答类型不同。 */
    private val storageGrants = ConcurrentHashMap<String, CompletableDeferred<io.github.jackwener.dsh.core.capability.tools.SafScope?>>()
    /** key → (sessionId, 授权卡要求目录)；授权兑现时据此登记根。 */
    private val storageGrantCtx = ConcurrentHashMap<String, Pair<String, String?>>()
    private val takeovers = ConcurrentHashMap<String, CompletableDeferred<TakeoverAnswer>>()
    /**
     * Sessions whose task was already continued automatically once (after an engine loss or an
     * offline failure). Kept across the continuation turn and after it, so a continuation that
     * fails again can never arm another one; cleared only when the user starts a new task (a
     * non-app prompt on an idle or network-waiting session, 重试) or stops the run.
     */
    private val autoContinued = ConcurrentHashMap.newKeySet<String>()
    /** 范围授权（工具 + 资源，带 TTL / 可撤销）；见 [ScopeGrants] / [ScopeKey]。 */
    private val sessionGrants = ScopeGrants()
    /** 本任务内授权：显式点卡发放，回合结束/撤销/TTL 到期即失效（见 [IntentGrants]）。 */
    private val intentGrants = IntentGrants()
    /** 审批→执行绑定（工具 + 参数摘要 + 引擎 generation）；见 [ApprovalBindings]。 */
    private val bindings = ApprovalBindings()
    /** 授权集合变动（发放/撤销/过期）时递增，界面据此重读 [activeGrants]。 */
    private val _grantsRevision = MutableStateFlow(0)
    val grantsRevision: StateFlow<Int> = _grantsRevision
    private val externalRoot: String get() = Environment.getExternalStorageDirectory().canonicalPath

    /**
     * the session's active scope grants for display (授权列表). Recomputed when the UI asks;
     * [grantsRevision] signals when to ask again.
     */
    fun activeGrants(sessionId: String): List<ScopeGrants.Grant> = sessionGrants.active(sessionId)

    /** Task-scoped grants of this conversation (本任务内授权); survives until the turn ends. */
    fun activeIntentGrants(sessionId: String): List<IntentGrants.Grant> = intentGrants.active(sessionId)

    /** the user revokes one scope grant mid-session; the next matching call shows a card again. */
    fun revokeGrant(sessionId: String, scope: ScopeKey) {
        if (sessionGrants.revoke(sessionId, scope)) _grantsRevision.update { it + 1 }
    }

    /** Revoke one task-scoped grant; the next matching call shows a card again. */
    fun revokeIntentGrant(sessionId: String, id: String) {
        if (intentGrants.revoke(sessionId, id)) _grantsRevision.update { it + 1 }
    }

    /**
     * Mints the task-scoped grant a user approved on a `task_plan` card. The same guards as every
     * other grant apply at the decision point: never after untrusted content entered the turn, and
     * never without its ledger entry (a grant whose audit write failed is withheld).
     * @return null when granted, otherwise the model-facing reason nothing was granted.
     */
    suspend fun grantTaskPlan(sessionId: String, scopes: List<ScopeKey>): String? {
        if (scopes.isEmpty()) return "the plan has no predicates"
        val live = flowOf(sessionId).value
        if (live.untrustedSinceUser) {
            return "content from an untrusted source arrived since the user's last message; ask again after the user confirms the plan"
        }
        val recorded = try {
            appendLocal(sessionId, ApprovalAudit.TYPE, ApprovalAudit.record(
                tool = TaskPlan.UID,
                scope = ApprovalAudit.SCOPE_INTENT_GRANT,
                result = ApprovalAudit.RESULT_ALLOW_INTENT,
                preset = live.preset.id,
                source = ApprovalAudit.SOURCE_APP,
                intentDigest = IntentScopes.digestOf(scopes),
            ), forcePersist = true)
            true
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            android.util.Log.w(TAG, "task plan audit write failed for $sessionId", t)
            false
        }
        if (!recorded) return "the plan could not be recorded in the audit ledger"
        intentGrants.grant(sessionId, scopes)
        _grantsRevision.update { it + 1 }
        return null
    }

    /**
     * Revoke everything the grants sheet (授权与记忆) shows (B02 P-A1-06): this session's scope and
     * task-scoped grants, ALL remembered exact calls (they are global) and this session's screen
     * trust. Never touches `experienceEnabled`. The persisted exact calls are cleared
     * asynchronously; until that write lands the sheet keeps showing them — no fake success.
     */
    fun revokeAllGrants(sessionId: String) {
        val removed = sessionGrants.revokeSession(sessionId) + intentGrants.revokeSession(sessionId)
        if (sessionId.isNotEmpty()) scope.launch {
            runCatching {
                if ((flowOf(rootOf(sessionId)).value.screenTrusted).isNotEmpty())
                    mutate(rootOf(sessionId)) { it.copy(screenTrusted = emptyMap()) }
            }.onFailure { android.util.Log.w(TAG, "revokeAllGrants: screen trust clear failed for $sessionId", it) }
            runCatching { settings.setApprovedCalls(emptyList()) }
                .onFailure { android.util.Log.w(TAG, "revokeAllGrants: clearing remembered calls failed", it) }
            _grantsRevision.update { it + 1 }
        }
        if (removed > 0) _grantsRevision.update { it + 1 }
    }

    /**
     * a SAF root was revoked (user action, TTL expiry or system reconcile). Every path-scoped
     * grant whose target lies under that root is dropped across all sessions, so a revoked folder
     * is never re-entered on an old "always allow". Called from [SafRootsStore.onRevoked].
     */
    private fun onSafRootRevoked(root: String) {
        if (sessionGrants.revokeUnder(root) + intentGrants.revokeUnder(root) > 0) _grantsRevision.update { it + 1 }
    }
    /** sessionId -> engine generation it was last resumed/created in. */
    private val resumedIn = ConcurrentHashMap<String, Int>()
    /** 工作目录 chosen for conversations that have not reached the engine yet (#76); sent before their first prompt. */
    private val _pendingWorkingDirectories = MutableStateFlow<Map<String, String>>(emptyMap())
    val pendingWorkingDirectories: StateFlow<Map<String, String>> = _pendingWorkingDirectories
    private val logSeqs = LogSeqs()
    private val localSeq = AtomicLong(-System.currentTimeMillis())
    /** Prompt attempts per session; an `app/error` is reported once per attempt (see [appendLocal]). */
    private val attempts = ConcurrentHashMap<String, Int>()
    private val errorReported = ConcurrentHashMap<String, Int>()
    /** viewer (a conversation screen) -> the session it shows. */
    private val viewers = ConcurrentHashMap<Any, String>()
    /**
     * Root sessions the app owns (a row it wrote, see [SessionVisibility]); only these and their
     * subagents (`root/child`) get a [status] entry. Plugins' background sessions run in the same
     * engine but must not drive the sidebar, the floating ball or the "running" notification's tap.
     */
    private val ownedRoots = ConcurrentHashMap.newKeySet<String>()

    /** Conversations deleted in this process: their ids are never prompted again (see [deleted]). */
    private val deletedIds = ConcurrentHashMap.newKeySet<String>()
    private val _deleted = MutableSharedFlow<String>(extraBufferCapacity = 16)
    /**
     * A conversation was deleted. A screen showing it moves to a new one: the engine keeps the deleted
     * session's log, so a message under the same id would continue it, or fail after an engine restart (#57).
     */
    val deleted: SharedFlow<String> = _deleted.asSharedFlow()

    private val _status = MutableStateFlow<Map<String, RowStatus>>(emptyMap())
    /** Live sidebar status per session (approval / question / running). */
    val status: StateFlow<Map<String, RowStatus>> = _status.asStateFlow()

    /** The session list (drawer, quick panel): [SessionVisibility.listed], the rule notifications share. */
    val conversations: Flow<List<SessionEntity>> = dao.observeTopLevel().map { rows -> Forks.listed(rows.filter(SessionVisibility::listed)) }

    /** A1: message-body hits for [q], via the FTS4 term index (see SearchIndex). */
    suspend fun search(q: String): List<SearchHit> {
        val match = SearchIndex.matchExpression(q) ?: return emptyList()
        return dao.search(match, 200).map { SearchHit(it.sessionId, it.seq, SearchIndex.snippet(it.text, q)) }
    }

    /** Where [sessionId] stands among its forks (#2): its source, and its latest edit / retry if it was replaced. */
    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    fun lineage(sessionId: String): Flow<Lineage> = dao.observe(sessionId).flatMapLatest { row ->
        val source = row?.forkOf?.let { dao.observe(it) } ?: kotlinx.coroutines.flow.flowOf(null)
        combine(source, dao.observeForks(sessionId)) { src, forks ->
            Lineage(ForkKind.of(row?.forkKind), src, forks.firstOrNull { !it.archived && ForkKind.of(it.forkKind)?.replacesSource == true })
        }
    }

    init {
        scope.launch { settings.settings.collect { _approvedCalls.value = it.approvedCalls } }
        // SAF 根撤销（含过期/对账）时，同步撤销所有落在那棵根下的路径范围授权。
        safRootsStore.get().onRevoked(::onSafRootRevoked)
        // Rows still marked running belong to a previous app process (both processes died): the
        // turn is gone, so show it as interrupted with 继续 rather than silently idle.
        scope.launch {
            dao.running().forEach { row ->
                dao.setRunning(row.id, false)
                if (row.parentId == null) appendLocal(row.id, "app/error", buildJsonObject {
                    put("kind", "engine_lost"); put("message", context.getString(R.string.err_interrupted_previous))
                })
            }
        }
    }
    fun observeSession(id: String): Flow<SessionEntity?> = dao.observe(id)

    suspend fun state(sessionId: String): StateFlow<SessionLive> = flowOf(sessionId)

    /** Markdown export of one session from its durable log (see [SessionMarkdown]). */
    suspend fun exportMarkdown(sessionId: String): String? {
        val entity = dao.get(sessionId) ?: return null
        val events = dao.events(sessionId).let { rows -> withContext(Dispatchers.Default) { rows.map { it.toLogged() } } }
        return SessionMarkdown.render(entity.title, Projector.conversation(events, running = false))
    }

    private suspend fun flowOf(sessionId: String): MutableStateFlow<SessionLive> = states[sessionId] ?: loadLock.withLock {
        states[sessionId]?.let { return it }
        val entity = dao.get(sessionId)
        if (entity != null && entity.parentId == null) ownedRoots += sessionId
        // Parsing a long log (tool results included) is real work: never on the caller's (often Main) thread.
        val events = dao.events(sessionId).let { rows -> withContext(Dispatchers.Default) { rows.map { it.toLogged() } } }
        val preset = entity?.preset?.let { PermissionPreset.of(it) } ?: settings.current().defaultPreset
        android.util.Log.i(TAG, "session $sessionId loaded: preset ${preset.id} (${if (entity?.preset != null) "session row" else "settings default"})")
        MutableStateFlow(SessionLive(sessionId, entity?.title ?: "", events, running = false, preset = preset, modeId = entity?.modeId,
            model = SessionModels.of(entity), exists = entity != null, hostId = entity?.hostId,
            queue = QueuePersistence.load(context, sessionId)))
            .also { states[sessionId] = it }
    }

    private suspend fun mutate(sessionId: String, f: (SessionLive) -> SessionLive) {
        val flow = flowOf(sessionId)
        val oldQueue = flow.value.queue
        val before = flow.value
        flow.update(f)
        val s = flow.value
        if (s.queue != oldQueue) QueuePersistence.save(context, sessionId, s.queue)
        val st = rowStatusOf(s)
        if (sessionId.substringBefore('/') in ownedRoots) _status.update { if (it[sessionId] == st) it else it + (sessionId to st) }
        // A turn that starts needing the user speaks once, when the need appears.
        val was = rowStatusOf(before)
        if (st != was && (st == RowStatus.Approval || st == RowStatus.Question)) Feedback.play(Feedback.Cue.Ask)
        updateWakeLock()
    }

    private fun rowStatusOf(s: SessionLive): RowStatus = when {
        s.approvals.isNotEmpty() || s.permissions.isNotEmpty() || s.takeovers.isNotEmpty() -> RowStatus.Approval
        s.questions.isNotEmpty() -> RowStatus.Question
        s.running -> RowStatus.Running
        s.held -> RowStatus.Held
        else -> RowStatus.Idle
    }

    private fun updateWakeLock() {
        // CPU stays awake only while some turn is actively running (not while it waits for the user, an unlock or the network).
        if (states.values.any { it.value.running && !it.value.hasPendingRequest && !it.value.waitingForUnlock && !it.value.waitingForNetwork }) wakeLock.hold() else wakeLock.release()
    }

    private fun EventEntity.toLogged() = LoggedEvent(seq, type, time, RpcJson.parseToJsonElement(json) as JsonObject)

    fun hasRunning() = states.values.any { it.value.running || it.value.runningCommand }

    /** Whether a conversation of [hostId] (null = this phone) runs. */
    fun hasRunning(hostId: String?) = states.values.any { (it.value.running || it.value.runningCommand) && it.value.hostId == hostId }

    /** The runtime of [hostId]'s conversations: this phone's engine (null) or that computer's dsh (#51). */
    private fun engineOf(hostId: String?): SdkEngine = hostId?.let(remotes::engine) ?: engine

    private val SdkEngine.hostId: String? get() = (this as? RemoteEngine)?.hostId

    /**
     * Where a new conversation runs (the home screen's workspace, #51): [hostId]'s dsh, or this phone (null).
     * Fixed once its row exists: its history lives in that runtime.
     */
    suspend fun setHost(sessionId: String, hostId: String?) {
        if (dao.get(sessionId) == null) mutate(sessionId) { if (it.exists) it else it.copy(hostId = hostId) }
    }

    /**
     * Runs the engine is executing now. A fresh prompt still waiting for the engine to start is not
     * one, but a running session that is steered (sent to again mid-turn) is: [prompt] leaves its
     * startingEngine unset, so a route change never restarts the engine under it.
     */
    fun hasEngineRuns() = states.values.any { (it.value.running && !it.value.startingEngine || it.value.runningCommand) && it.value.hostId == null }

    fun newSessionId(): String = UUID.randomUUID().toString()

    /**
     * Which session [viewer] (a conversation screen: home, quick panel) shows; null when it goes
     * away. A session counts as seen while any viewer shows it (clears its completed-unread dot); also
     * called again when the screen comes back to the front. Seeing it clears its notification (#43).
     */
    fun setViewing(viewer: Any, sessionId: String?) {
        if (sessionId == null) viewers.remove(viewer) else viewers[viewer] = sessionId
        if (sessionId != null) _viewing.value = sessionId
        else if (viewers.isEmpty()) _viewing.value = null
        if (sessionId != null) {
            runCatching { Notifications.cancelSession(context, sessionId) }
            scope.launch { dao.setUnread(sessionId, false) }
        }
    }

    /**
     * A session the engine runs for someone else ([SessionVisibility]): it reported events, but the app never
     * wrote a row for it (a plugin's background session). Links to it open nothing. A new conversation that
     * is still being created (quick panel 在应用中打开, a deferred run) has no engine events yet and is not one.
     */
    suspend fun isForeign(sessionId: String): Boolean =
        dao.get(sessionId) == null && states[sessionId]?.value?.events?.any { it.seq >= 0 } == true

    private fun isViewed(sessionId: String) = sessionId in viewers.values

    /**
     * The user cannot see this session's card: the app is in the background, or it is in the
     * foreground on a different screen/session. Only then is the notification the entry — when the
     * card is on screen it owns the request and the notification would be a second, duplicate prompt.
     */
    private fun cardUnseen(sessionId: String) = !AppVisibility.isForeground || !isViewed(sessionId)

    /** Subagent logs, from the live per-session state (loaded once, then kept current by the event stream). */
    suspend fun childEvents(sessionId: String): List<List<LoggedEvent>> =
        dao.children(sessionId).map { c -> flowOf(c.id).value.events }

    /** Every subagent's log under [sessionId], theirs included (a subagent may start its own; depth as in [rootOf]). */
    suspend fun subagentEvents(sessionId: String): List<List<LoggedEvent>> {
        val out = mutableListOf<List<LoggedEvent>>()
        var level = listOf(sessionId)
        repeat(8) {
            level = level.flatMap { dao.children(it) }.map { it.id }.ifEmpty { return out }
            level.forEach { out += flowOf(it).value.events }
        }
        return out
    }

    /** The composer took the [SessionLive.restoredDraft]. */
    fun consumeRestoredDraft(sessionId: String) = scope.launch { mutate(sessionId) { it.copy(restoredDraft = null) } }

    /** Q-27: an external/tool result entered this session's model context; used for the approval warning. */
    suspend fun noteUntrustedContent(sessionId: String, source: String = "external", summary: String? = null) {
        if (sessionId.isEmpty()) return
        val owner = rootOf(sessionId)
        mutate(owner) {
            if (it.untrustedSinceUser && source in it.untrustedSources) it
            else it.copy(untrustedSinceUser = true, untrustedSources = it.untrustedSources + source,
                untrustedSummaries = if (summary.isNullOrBlank()) it.untrustedSummaries
                    else it.untrustedSummaries + (source to summary.take(64)),
                untrustedEpoch = it.untrustedEpoch + 1)
        }
        // Pending merged cards were shown before untrusted content entered the turn; fail closed
        // instead of letting an earlier decision broadcast into the new context.
        approvalUnits.invalidate(owner).forEach { (rk, ro) -> approvals[rk]?.complete(ro) }
    }

    /** Explicit user decision to trust the external content already read in this turn. */
    fun clearUntrusted(sessionId: String) {
        if (sessionId.isEmpty()) return
        scope.launch { mutate(rootOf(sessionId)) { it.copy(untrustedSinceUser = false, untrustedSources = emptySet(), untrustedSummaries = emptyMap()) } }
    }

    /** Explicit, session-scoped, revocable user trust in one structural screen target. */
    fun trustScreenTarget(sessionId: String, key: String) {
        if (sessionId.isEmpty() || key.isBlank()) return
        scope.launch { mutate(rootOf(sessionId)) { it.copy(screenTrusted = it.screenTrusted + (key to it.untrustedEpoch)) } }
    }

    fun revokeScreenTarget(sessionId: String, key: String) {
        if (sessionId.isEmpty()) return
        scope.launch { mutate(rootOf(sessionId)) { it.copy(screenTrusted = it.screenTrusted - key) } }
    }

    fun trustedScreenTargets(sessionId: String): Map<String, Long> = states[sessionId]?.value?.screenTrusted ?: emptyMap()

    // ---- sending ---------------------------------------------------------------------------------

    /**
     * User send from the composer. While a run is active the message waits in the app-side queue
     * (dsh 排队发送) unless [now] is set (插话发送) or it carries images: then it is steered into the
     * running turn ([steer]).
     */
    suspend fun send(sessionId: String, text: String, images: List<Pair<String, String>> = emptyList(), now: Boolean = false,
                     stopFirst: Boolean = false) {
        // The session's preset is the store's (row value, or the settings default for a new id;
        // setPreset changes it): a caller's copy can belong to the previously shown session.
        val initial = flowOf(sessionId).value
        // A plugin's "/" command (#100) runs now, in the engine's command registry; a "/word" no plugin has is a message.
        if (initial.hostId == null && PluginCommand.nameOf(text)?.let { pluginCommand(it) } != null) { command(sessionId, text.trim(), images); return }
        // Re-read after pluginCommand() may have suspended (the running turn may have finished meanwhile).
        val live = flowOf(sessionId).value
        Feedback.play(Feedback.Cue.Send)
        // "立即发送": stop the running turn (keeping its StopSummary) and start this as a new turn.
        if (stopFirst && live.running) {
            stop(sessionId)
            prompt(sessionId, text, images = images)
            return
        }
        // Stock remote dsh has no steer mode (#51): queue text instead of sending a concurrent session/prompt.
        if (live.running && (!now || live.hostId != null) && images.isEmpty()) {
            mutate(sessionId) { it.copy(queue = it.queue + QueuedMessage(UUID.randomUUID().toString(), text)) }
            return
        }
        if (live.running && live.hostId != null) {
            // Remote turn running with images: don't send a second concurrent session/prompt that fails the active turn.
            if (text.isNotBlank()) mutate(sessionId) { it.copy(queue = it.queue + QueuedMessage(UUID.randomUUID().toString(), text)) }
            return
        }
        if (live.steerable) steer(sessionId, text, images) else prompt(sessionId, text, images = images)
    }

    /** Third-party plugins' "/" commands (#100), as the engine last reported them. */
    val pluginCommands: StateFlow<List<PluginCommand>> by lazy { extensions.get().store.commands }

    /** The "/" list opened: ask a running engine again (never started just for this). */
    fun refreshPluginCommands() {
        if (engine.state.value == EngineState.Ready) scope.launch { extensions.get().store.refreshCommands() }
    }

    /** Whether any third-party plugin bundle is enabled on disk (avoids booting a stopped engine for every `/word`). */
    private fun mayHaveEnabledPlugins(): Boolean {
        val known = extensions.get().store.list.value
        if (known != null) return known.plugins.any { it.enabled }
        val manifest = java.io.File(context.filesDir, "dsh-home/profiles/android/package.json")
        return runCatching { manifest.exists() && manifest.readText().contains("\"dependencies\"") }.getOrDefault(false)
    }

    /** The plugin command [name], asking the engine (started if needed only when plugins may be enabled). */
    private suspend fun pluginCommand(name: String): PluginCommand? {
        pluginCommands.value.firstOrNull { it.name == name }?.let { return it }
        if (engine.state.value != EngineState.Ready && !mayHaveEnabledPlugins()) return null
        return extensions.get().store.refreshCommands()?.firstOrNull { it.name == name }
    }

    /**
     * Runs a plugin's command [line] through `session/query` (js patch 25, ENGINE-CONTRACT §2.8): dsh's registry
     * runs the handler without a model turn and logs `command/run` / `command/done`, which the conversation shows.
     * What the command does to the conversation arrives as ordinary events (a rewind's replacement marker, a turn
     * it starts). A failure before the engine ran it is logged as an `app/command` record.
     */
    private suspend fun command(sessionId: String, line: String, images: List<Pair<String, String>>) {
        val now = System.currentTimeMillis()
        val existing = dao.get(sessionId)
        val live = flowOf(sessionId).value
        val runsBefore = live.events.count { it.type == "command/run" }
        val ownModel = live.model ?: settings.current().takeIf { existing == null && ruleIdOfSession(sessionId) == null && live.hostId == null }?.let(SessionModels::default)
        if (existing == null) dao.upsert(SessionEntity(sessionId, line.lineSequence().first().take(40), now, now, null, preset = live.preset.id, modeId = live.modeId,
            modelProvider = ownModel?.provider, modelId = ownModel?.model, modelEffort = ownModel?.effort, hostId = live.hostId))
        mutate(sessionId) { it.copy(exists = true, runningCommand = true, model = it.model ?: ownModel) }
        ownedRoots += sessionId
        engine.cancelIdleShutdown()
        var queried = false
        try {
            val model = runModel(sessionId)
            val sdk = engine.sdk(engine.sessionRoute(model))
            engine.markSessionOpened()
            val gen = engine.generation
            if (resumedIn[sessionId] != gen && (live.events.none { it.seq >= 0 } || resume(sdk, sessionId))) resumedIn[sessionId] = gen
            // A command may start a turn (a plugin's follow-up): the conversation's settings go first, as for a prompt.
            // P0′-SEC T0-5: fail closed like the prompt path — a command must not run if the engine
            // did not accept the current permission preset (it would otherwise run with the engine's own default).
            if (!sendPreset(sdk, sessionId, flowOf(sessionId).value.preset)) {
                android.util.Log.e(TAG, "command in $sessionId: permission preset sync failed; aborting")
                appendLocal(sessionId, "app/command", buildJsonObject {
                    put("line", line)
                    put("error", context.getString(R.string.err_permission_sync))
                })
                return
            }
            sendMode(sdk, sessionId, flowOf(sessionId).value.modeId)
            sendModel(sdk, sessionId, engine.sessionRoute(model))
            sendPendingWorkingDirectory(sdk, sessionId)
            val req = buildJsonObject {
                put("sessionId", sessionId)
                putJsonArray("contentBlocks") {
                    addJsonObject { put("type", "text"); put("text", line) }
                    images.forEach { (mime, data) -> addJsonObject { put("type", "image"); put("mimeType", mime); put("data", data) } }
                }
            }
            queried = true
            val resp = try {
                sdk.request("session/query", req) as? JsonObject
            } catch (e: JsonRpcException) {
                if (!SessionOpen.alreadyExists(e.message) || sessionId in deletedIds) throw e
                if (!resume(sdk, sessionId)) throw e
                resumedIn[sessionId] = gen
                sendPreset(sdk, sessionId, flowOf(sessionId).value.preset)
                sendMode(sdk, sessionId, flowOf(sessionId).value.modeId)
                sendModel(sdk, sessionId, engine.sessionRoute(model))
                sendPendingWorkingDirectory(sdk, sessionId)
                sdk.request("session/query", req) as? JsonObject
            }
            if (resp?.s("kind") == "prompt") {
                // Plugin command disappeared since list refresh: session/query fell through to a regular prompt.
                dao.setRunning(sessionId, true)
                mutate(sessionId) { it.copy(running = true, runStartedAt = it.runStartedAt ?: System.currentTimeMillis()) }
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(TAG, "command in $sessionId failed: ${e.message}")
            // A handler that threw is already logged by the engine (its command/done); let queued notifications drain before checking.
            if (queried && e is JsonRpcException) delay(60)
            val logged = flowOf(sessionId).value.events.count { it.type == "command/run" } > runsBefore
            if (!logged) appendLocal(sessionId, "app/command", buildJsonObject {
                put("line", line)
                put("error", e.message ?: e.javaClass.simpleName)
            })
        } finally {
            mutate(sessionId) { it.copy(runningCommand = false) }
            if (!hasRunning(null)) engine.scheduleIdleShutdown()
        }
    }

    fun removeQueued(sessionId: String, id: String) = scope.launch { mutate(sessionId) { s -> s.copy(queue = s.queue.filterNot { it.id == id }) } }

    /** 立即发送 on a queued message: steered into the running turn, or a new prompt when none runs. */
    suspend fun sendQueuedNow(sessionId: String, id: String) {
        val live = flowOf(sessionId).value
        val q = live.queue.firstOrNull { it.id == id } ?: return
        // A computer's stock dsh has no steer mode (#51): it cannot take a message into the running turn
        // (a second concurrent session/prompt would fail that turn). "Send now" promotes it to the head
        // of the queue — the next turn sends it first — instead of silently doing nothing. Locally the
        // same gesture steers into the running turn; both mean "this one goes first".
        if (live.running && live.hostId != null) {
            if (live.queue.firstOrNull()?.id == id) return
            mutate(sessionId) { s -> s.copy(queue = listOf(q) + s.queue.filterNot { it.id == id }) }
            return
        }
        mutate(sessionId) { s -> s.copy(queue = s.queue.filterNot { it.id == id }) }
        if (flowOf(sessionId).value.steerable) steer(sessionId, q.text) else prompt(sessionId, q.text)
    }

    /** A turn runs in the engine now (not one waiting for the engine to start or for the network). */
    private val SessionLive.steerable get() = running && !startingEngine && !waitingForNetwork &&
        // A computer's stock dsh has no steer mode (js patch 21): there a message waits for the turn (#51).
        hostId == null

    /**
     * 超出 [LongTextAttachment.MIN_CHARS] 的用户输入先脱敏、再写成一次性文件，返回送模型的短引用。
     * 本地会话才有引擎可读的 home/attachments；自动化与远程会话保持原样。
     */
    private fun longTextAsFile(sessionId: String, text: String, hostId: String?): String? =
        if (hostId != null || ruleIdOfSession(sessionId) != null) null else LongTextAttachment.create(context, text)

    /**
     * Sends [text] into the running turn (`session/prompt` `mode: 'steer'`, ENGINE-CONTRACT §2): dsh
     * claims it at the turn's next step boundary, so the model sees it before its next request. It
     * shows at once as a pending bubble ([SessionLive.steers]) that the logged `user/message`
     * replaces ([SessionLive.withLogged]). A refused steer is not lost: while the run lasts it goes to
     * the queue (sent after the turn); with images, or once the run is over, through [prompt].
     */
    private suspend fun steer(sessionId: String, text: String, images: List<Pair<String, String>> = emptyList()) {
        val id = UUID.randomUUID().toString()
        // pending bubble 用原文：用户该看到自己输入的内容；送引擎的副本才脱敏。
        mutate(sessionId) { it.withSteer(SteerMessage(id, text, images.size)).copy(untrustedSinceUser = false, untrustedSources = emptySet(), untrustedSummaries = emptyMap()) }
        // The user spoke: the capability guards start again, as for a prompt (steering stays the same task).
        capabilities.onUserPrompt(sessionId, text)
        // 发送前脱敏，与 prompt() 同一套规则：插话同样会把凭据送进模型。
        val sentText = longTextAsFile(sessionId, text, flowOf(sessionId).value.hostId) ?: InputRedactor.redact(text)
        try {
            // Use this conversation's own model route, exactly as prompt() does (#53). The default route
            // can demand DeepSeek credentials even when the session runs on a third-party/plugin model,
            // which refuses every steer and silently dumps it into the queue.
            val model = runModel(sessionId)
            val result = engine.sdk(engine.sessionRoute(model)).request("session/prompt", buildJsonObject {
                put("sessionId", sessionId)
                putJsonArray("contentBlocks") {
                    CardNotes.pending(flowOf(sessionId).value.events)?.let { addJsonObject { put("type", "text"); put("text", it) } }
                    addJsonObject { put("type", "text"); put("text", sentText) }
                    images.forEach { (mime, data) -> addJsonObject { put("type", "image"); put("mimeType", mime); put("data", data) } }
                }
                put("mode", "steer")
            }) as? JsonObject
            mutate(sessionId) { it.steerAccepted(id, result?.s("messageId")) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            android.util.Log.w(TAG, "steer into $sessionId refused: ${e.message}")
            val live = flowOf(sessionId).value
            // Already handed back (the run stopped or the engine was lost meanwhile).
            if (live.steers.none { it.id == id }) return
            if (images.isEmpty() && live.running) { mutate(sessionId) { it.steersQueued(listOf(id)) }; return }
            mutate(sessionId) { s -> s.copy(steers = s.steers.filterNot { it.id == id }) }
            prompt(sessionId, text, images = images)
        }
    }

    /**
     * Sends a prompt to the engine; creates the session row on first use. Never throws for
     * engine problems: a failure becomes an `app/error` record in the log (shown as a failed
     * turn with a retry affordance) and the session goes back to idle.
     */
    suspend fun prompt(sessionId: String, text: String, ruleId: Long? = null, images: List<Pair<String, String>> = emptyList(), attachments: List<JsonObject> = emptyList(), fromApp: Boolean = false) {
        canceledTurns.remove(sessionId)
        val now = System.currentTimeMillis()
        val existing = dao.get(sessionId)
        val live = flowOf(sessionId).value
        val cfg = settings.current()
        attempts.merge(sessionId, 1, Int::plus)
        // 来源由调用方证明，不能靠正文前缀：APP_PROMPT_PREFIX 是普通字符串 "[DSH] "，用户若在闲置
        // 会话输入 "[DSH] password=hunter2" 曾能冒充 App 提示词、跳过脱敏，明文进标题和引擎请求；
        // 同一文本走 steer() 却会被脱敏。只有 App 内部发出的 CONTINUE_* 控制消息传 fromApp=true。
        // 文本里的前缀仍保留（投影折叠语义靠它），但脱敏豁免/能力守卫不依赖这个可伪造的前缀。
        val appPrompt = fromApp
        // 发送前脱敏：用户贴进聊天框的凭据（sk-… / ghp_… / Bearer … / 私钥块 / api_key=…）不送进模型。
        // 在这里（prompt 入口）一次处理，后面的会话标题、retryText、送引擎都自然用脱敏后的值；
        // 若只在送引擎那一步做，标题会把密钥明文存进会话列表，重试又会把原文再送一次。
        // 长文本先脱敏再落成一次性文件，只送短引用；短文本与内部/自动化消息仍走原来的脱敏路径。
        val sentText = if (appPrompt) text else longTextAsFile(sessionId, text, live.hostId) ?: InputRedactor.redact(text)
        // Steering a running turn (also a queued message sent now) stays part of the same task.
        if (!appPrompt && (!live.running || live.waitingForNetwork)) autoContinued.remove(sessionId)
        if (!appPrompt) capabilities.onUserPrompt(sessionId, text)
        // A prompt the app sent for the user is not re-sent verbatim by 重试 (that asks to continue).
        val retryText = sentText.takeUnless { appPrompt }
        if (existing?.parentId == null) ownedRoots += sessionId
        // A conversation the user starts keeps its own model from now on (#53): the one picked in the
        // composer, else a copy of the default. Automation runs keep following the default.
        val ownModel = live.model ?: cfg.takeIf { existing == null && ruleId == null && ruleIdOfSession(sessionId) == null && live.hostId == null }?.let(SessionModels::default)
        if (existing == null) dao.upsert(SessionEntity(sessionId, sentText.lineSequence().first().take(40), now, now, ruleId, running = true, preset = live.preset.id, modeId = live.modeId,
            modelProvider = ownModel?.provider, modelId = ownModel?.model, modelEffort = ownModel?.effort, hostId = live.hostId))
        else dao.setRunning(sessionId, true)
        // Steering a running session keeps it an engine run (no startingEngine): see hasEngineRuns.
        mutate(sessionId) { it.copy(running = true, held = false, exists = true, runStartedAt = it.runStartedAt.takeIf { _ -> live.running } ?: now,
            startingEngine = it.startingEngine || !live.running, waitingForNetwork = false, model = it.model ?: ownModel,
            untrustedSinceUser = if (appPrompt) it.untrustedSinceUser else false,
            untrustedSummaries = if (appPrompt) it.untrustedSummaries else emptyMap(),
            untrustedSources = if (appPrompt) it.untrustedSources else emptySet()) }
        val target = engineOf(live.hostId)
        target.cancelIdleShutdown()
        if (live.hostId == null && ruleIdOfSession(sessionId) != null && engine.restarts.open && engine.state.value != EngineState.Ready) {
            // Circuit breaker open: automations do not restart a crash-looping engine (Doctor shows why).
            fail(sessionId, "engine", context.getString(R.string.err_engine_crash_loop), null, retryText)
            return
        }
        // Checked before the engine sees the prompt (#92): dsh would move an unreachable working directory back
        // to home for good, and the user's choice would be lost with a missing permission or SD card.
        if (live.hostId == null) workingDirectoryProblem(sessionId)?.let { (path, why) ->
            val message = context.getString(if (why == Workspace.Unavailable.SharedStorage) R.string.workdir_err_access else R.string.workdir_err_missing, path)
            fail(sessionId, WORKDIR_ERROR, message, why.name, retryText)
            return
        }
        try {
            // A computer's dsh (#51) runs on the host's own model route and has none of the Android extensions.
            val model = if (target.androidExtensions) runModel(sessionId) else null
            val sdk = if (target is RemoteEngine) target.sdk() else engine.sdk(engine.sessionRoute(model!!))
            mutate(sessionId) { it.copy(startingEngine = false) }
            target.markSessionOpened()
            val gen = target.generation
            if (resumedIn[sessionId] != gen && (live.events.none { it.seq >= 0 } || resume(sdk, sessionId))) resumedIn[sessionId] = gen
            // The guard needs the conversation's permission mode (ENGINE-CONTRACT: android/session/permission),
            // plugin-mode its session mode (android/session/mode); both are re-sent before every prompt,
            // also after a resume (a new engine generation knows neither).
            if (model != null) {
                // P0′-SEC T0-5: fail closed if the engine rejects the permission preset. An engine
                // that missed android/session/permission must not run the turn with its own (full) default.
                if (!sendPreset(sdk, sessionId, flowOf(sessionId).value.preset)) {
                    fail(sessionId, PERMISSION_SYNC_ERROR, context.getString(R.string.err_permission_sync), null, retryText)
                    return
                }
                sendMode(sdk, sessionId, flowOf(sessionId).value.modeId)
                // Its level is checked against what this engine reported (refreshed at start).
                sendModel(sdk, sessionId, engine.sessionRoute(model))
            }
            // Stock dsh's session/working-directory/set (a remote conversation never has one pending: no phone folder there, #51).
            sendPendingWorkingDirectory(sdk, sessionId)
            // What the user undid on result cards since the model last heard from them (§3): a note before the message.
            val note = CardNotes.pending(flowOf(sessionId).value.events)
            // L2 user memory: one frozen snapshot on the first user prompt of a local conversation.
            // Mid-session writes never mutate this prompt prefix, keeping the model's cache stable.
            val snapshot = if (!appPrompt && live.hostId == null && cfg.memoryEnabled &&
                live.events.none { it.isHumanPrompt() }) {
                val entries = memory.memoriesNow()
                val chosen = MemoryLogic.selectForInjection(entries, text, now = now)
                if (chosen.isEmpty()) ""
                else {
                    val snapshotText = MemoryLogic.snapshot(entries, text, now = now)
                    // One local audit record of exactly which memories entered the prompt prefix.
                    val active = entries.filterNot { MemoryLogic.isExpired(it, now) }
                    appendLocal(sessionId, "app/memory", buildJsonObject {
                        putJsonArray("keys") { chosen.forEach { add(it.key) } }
                        put("count", active.size)
                        put("injected", chosen.size)
                        put("omitted", (active.size - chosen.size).coerceAtLeast(0))
                        put("expired", (entries.size - active.size).coerceAtLeast(0))
                        put("tokens", MemoryLogic.estimateTokens(snapshotText))
                    })
                    snapshotText
                }
            } else ""
            val request = buildJsonObject {
                put("sessionId", sessionId)
                putJsonArray("contentBlocks") {
                    if (snapshot.isNotEmpty()) addJsonObject { put("type", "text"); put("text", snapshot) }
                    note?.let { addJsonObject { put("type", "text"); put("text", it) } }
                    // sentText: credentials the user pasted are already masked (see the top of prompt()).
                    addJsonObject { put("type", "text"); put("text", sentText) }
                    // An edited / retried message's own attachments (#2): dsh's durable references, sent as they were stored.
                    attachments.forEach { add(it) }
                    images.forEach { (mime, data) -> addJsonObject { put("type", "image"); put("mimeType", mime); put("data", data) } }
                }
            }
            try {
                sdk.request("session/prompt", request)
            } catch (e: JsonRpcException) {
                // #57: the engine has this session, but not open in this generation (it was opened in an earlier one
                // before any of its events reached the app, so it was not resumed above): open it, then prompt again.
                if (!SessionOpen.alreadyExists(e.message) || sessionId in deletedIds) throw e
                android.util.Log.w(TAG, "session $sessionId exists in the engine but was not open: resuming it (${e.message})")
                if (!resume(sdk, sessionId)) throw e
                resumedIn[sessionId] = gen
                if (model != null) {
                    if (!sendPreset(sdk, sessionId, flowOf(sessionId).value.preset)) {
                        fail(sessionId, PERMISSION_SYNC_ERROR, context.getString(R.string.err_permission_sync), null, retryText)
                        return
                    }
                    sendMode(sdk, sessionId, flowOf(sessionId).value.modeId)
                    sendModel(sdk, sessionId, engine.sessionRoute(model))
                }
                sendPendingWorkingDirectory(sdk, sessionId)
                sdk.request("session/prompt", request)
            }
        } catch (e: RemoteException) {
            fail(sessionId, RemoteErrors.KIND, RemoteErrors.message(context, e), e.kind.name, retryText)
        } catch (e: NoCredentialsException) {
            fail(sessionId, "no_credentials", e.message ?: "", null, retryText)
        } catch (e: SessionModelRefused) {
            fail(sessionId, "engine", context.getString(R.string.err_session_model, e.label, e.message ?: ""), null, retryText)
        } catch (e: EngineBackgroundStartException) {
            // Android 12+ refused the engine's foreground service from the background (e.g. battery
            // optimization re-enabled): degrade to a notification that runs the task when tapped.
            val rule = ruleId ?: ruleIdOfSession(sessionId)
            fail(sessionId, "engine", context.getString(R.string.err_bg_start), null, retryText)
            val label = rule?.let { rules.get(it) }?.let { runCatching { RpcJson.decodeFromString(RuleSpec.serializer(), it.specJson).name }.getOrNull() }
                ?: dao.get(sessionId)?.title ?: text.take(40)
            DeferredRuns.post(context, sessionId, text, rule, label)
        } catch (e: EngineStartException) {
            fail(sessionId, "engine", e.message ?: "", e.log, retryText)
        } catch (e: JsonRpcException) {
            // A computer's dsh refused the request or its link closed meanwhile: not the phone's engine.
            if (target is RemoteEngine) fail(sessionId, RemoteErrors.KIND, e.message ?: "", e.code.toString(), retryText)
            else fail(sessionId, "engine", e.message ?: "", e.code.toString(), retryText)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(sessionId, "engine", e.message ?: e.javaClass.simpleName, null, retryText)
        }
    }

    /**
     * Re-opens a session logged in an earlier engine generation. dsh's resume can fail transiently
     * (the dead generation's journal lease, a timeout), and a prompt without it would start a
     * context-less session, so it is retried once; an unresumed session tries again on its next
     * prompt in this generation instead of being marked resumed.
     */
    private suspend fun resume(sdk: io.github.jackwener.dsh.core.engine.JsonRpcPeer, sessionId: String): Boolean {
        repeat(2) { attempt ->
            try {
                sdk.request("session/resume", buildJsonObject { put("sessionId", sessionId) })
                return true
            } catch (e: JsonRpcException) {
                if (e.message?.contains("already open") == true) return true
                android.util.Log.w(TAG, "session/resume $sessionId failed (attempt ${attempt + 1}): ${e.message}")
                if (attempt == 0) delay(RESUME_RETRY_MS)
            }
        }
        return false
    }

    /** Fire-and-forget [prompt] in the store's own scope (callers that are about to go away, e.g. a notification trampoline). */
    fun launchPrompt(sessionId: String, text: String, ruleId: Long? = null) { scope.launch { prompt(sessionId, text, ruleId) } }

    /**
     * Re-sends after a failure (重试): retries the prompt, or asks to continue. The session shows
     * as running right away, so the button cannot fire twice while the engine restarts. The engine
     * is restarted only for an `engine` error on a live engine (it may be wedged) and only when no
     * other session is running; a lost engine (`engine_lost`) is already gone, and the prompt
     * starts a fresh one.
     */
    suspend fun retry(sessionId: String, error: TurnError) {
        if (flowOf(sessionId).value.running) return
        // The user asked for a new attempt: it may be continued automatically once again.
        autoContinued.remove(sessionId)
        mutate(sessionId) { it.copy(running = true, startingEngine = true, runStartedAt = System.currentTimeMillis()) }
        val othersRunning = states.values.any { it.value.running && it.value.sessionId != sessionId }
        if (error.kind == "engine" && flowOf(sessionId).value.hostId == null && engine.state.value == EngineState.Ready && !othersRunning) {
            val key = runtimeKey(engine)
            stoppingRuntimes += key
            try { engine.stop() } finally { stoppingRuntimes -= key }
            // The user tapped Stop while the engine restarted.
            if (!flowOf(sessionId).value.running) return
        }
        prompt(sessionId, error.retryText ?: context.getString(R.string.retry_continue_prompt))
    }

    /**
     * 继续 on a turn's end card (work remains: the model stopped with open todos, the continuation
     * cap, a budget, the output cap). Logs a [USER_CONTINUE] notice, so the continuation folds into
     * the ended turn (one task), then sends the app's continuation prompt, which tells the model not
     * to repeat what already took effect.
     */
    suspend fun continueTask(sessionId: String) {
        if (flowOf(sessionId).value.running) return
        autoContinued.remove(sessionId)
        appendLocal(sessionId, "app/notice", buildJsonObject { put("kind", USER_CONTINUE); put("text", context.getString(R.string.user_continue_notice)) })
        prompt(sessionId, CONTINUE_TASK, ruleIdOfSession(sessionId), fromApp = true)
    }

    private suspend fun fail(sessionId: String, kind: String, message: String, code: String?, retryText: String?) {
        dao.setRunning(sessionId, false)
        appendLocal(sessionId, "app/error", buildJsonObject {
            put("kind", kind); put("message", message)
            code?.let { put("code", it) }
            retryText?.let { put("retryText", it) }
        })
        mutate(sessionId) { it.idle() }
        val hostId = flowOf(sessionId).value.hostId
        if (!hasRunning(hostId)) engineOf(hostId).scheduleIdleShutdown()
    }

    // ---- result cards (docs/RESULT-CARDS.md) -------------------------------------------------------

    /** A device tool's card: an `app/card` record (within the size limits) the conversation attaches to call [callId]. */
    suspend fun recordCard(sessionId: String, callId: String, tool: String, card: Card) {
        val c = Cards.bounded(card) ?: return
        appendLocal(sessionId, CARD_EVENT, buildJsonObject { put("callId", callId); put("tool", tool); put("card", Cards.encode(c)) })
    }

    /** Whether call [callId]'s change can still be put back from its card (the turn's window is checked on tap). */
    fun canUndo(sessionId: String, callId: String) = undo.has(sessionId, callId)

    /**
     * 撤销 on a Change card (§3): restores what that call changed, without the model, while its turn's window is
     * open and the value is still the one it left. Logs an `app/undo` record: the card shows 已撤销, the
     * conversation a note, and the model hears of it with the next message ([CardNotes]).
     */
    suspend fun undoCard(sessionId: String, callId: String): UndoLedger.Outcome {
        val live = flowOf(sessionId).value
        if (live.running) return UndoLedger.Outcome.TooEarly
        val turn = Projector.conversation(live.events, false).turns.lastOrNull { t -> t.blocks.any { it is Block.Tool && it.callId == callId } }
            ?: return UndoLedger.Outcome.Gone
        val outcome = undo.undo(sessionId, callId, turn.endTime)
        if (outcome is UndoLedger.Outcome.Done) {
            val e = outcome.entry
            appendLocal(sessionId, UNDO_EVENT, buildJsonObject {
                put("callId", callId); put("tool", e.tool)
                put("text", context.getString(R.string.card_undone_notice, e.label, e.from))
                put("note", "${e.tool}: ${e.label} was set back from ${e.to} to ${e.from}")
            })
        }
        return outcome
    }

    private suspend fun appendLocal(sessionId: String, type: String, data: JsonObject, forcePersist: Boolean = false): Boolean {
        // A decision made just before deletion must not re-create a ledger entry for a session the
        // user already removed (the in-flight approval is not cancelled by delete()).
        // Return whether an event was actually recorded: the audit ledger uses this to avoid
        // granting an authorization with no backing entry when the session was deleted mid-approval.
        if (sessionId in deletedIds) return false
        flowOf(sessionId)
        if (type == "app/error") {
            // One prompt attempt reports one error: the prompt's own failure and the engine-loss
            // callback can both describe the same crash. A retry is a new attempt and shows again.
            val attempt = attempts[sessionId] ?: 0
            if (errorReported.put(sessionId, attempt) == attempt) return false
        }
        val lastLocalTime = states[sessionId]?.value?.events?.lastOrNull { it.seq < 0 }?.time ?: 0L
        val time = maxOf(System.currentTimeMillis(), lastLocalTime + 1L)
        val e = LoggedEvent(localSeq.decrementAndGet(), type, time, data)
        // Normally only conversations (sessions rows) persist their events; a plugin's background
        // root session has no row. Approval audits must survive a restart even there: the events
        // table has no session FK (only [sessionId, seq], seq globally unique), so an audit event
        // can be stored under its session id without creating a sessions row or a migration.
        if (forcePersist || dao.get(sessionId) != null) {
            dao.insertEvent(EventEntity(sessionId, e.seq, type, data.toString(), e.time))
            indexEvent(sessionId, e.seq, type, data)
        }
        mutate(sessionId) { s -> if (s.events.any { it.seq == e.seq }) s else s.copy(events = s.events + e) }
        if (type == "app/error") Feedback.play(Feedback.Cue.Error)
        return true
    }

    /** Per-runtime set while this store stops a runtime itself; unrelated runtimes still handle losses (#51). */
    private val stoppingRuntimes = ConcurrentHashMap.newKeySet<String>()
    private fun runtimeKey(target: SdkEngine) = target.hostId ?: "__local__"
    private val titleLock = Mutex()

    /** Stops every run of this phone's engine (a whole-runtime hard stop: Doctor, key changes). */
    suspend fun stop() = stopEngine()

    /**
     * Stops [sessionId]'s running turn only: `session/cancel` (upstream per-session cancel since dsh
     * 0.3) stops that turn, the runtime and its other conversations keep running — this phone's
     * engine and a computer's dsh (#51) alike. A runtime that has no live channel yet (still
     * starting) still takes the old whole-runtime stop.
     */
    suspend fun stop(sessionId: String) = stopTurn(sessionId, held = false)

    /**
     * 暂停/持有当前回合：与 [stop] 同样收尾（记 StopSummary、落 app/stopped、清卡片），但进入
     * [SessionLive.held] 态，保留部分输出，行状态显示 Held，等用户「继续」。与 stop 的区别只在
     * 语义（继续 vs 放弃）。
     */
    suspend fun hold(sessionId: String) {
        if (!flowOf(sessionId).value.running) return
        stopTurn(sessionId, held = true)
    }

    /** 正在被 per-session 取消的会话：它随后到达的 `session.status` 收尾不得自动发队列里的下一条消息。 */
    private val stoppingTurns = ConcurrentHashMap.newKeySet<String>()

    /** 已被用户停止的回合：它迟到的审批一律拒绝，直到用户开启新回合。 */
    private val canceledTurns = ConcurrentHashMap.newKeySet<String>()

    private suspend fun stopTurn(sessionId: String, held: Boolean) {
        val live = flowOf(sessionId).value
        if (!live.running) return
        stoppingTurns += sessionId
        try {
            val target = engineOf(live.hostId)
            if (!target.cancelTurn(sessionId) && live.startingEngine) {
                // 通道还没起来（引擎在启动 / 主机在连接）：取消发不出去，退回整运行时停止（旧行为）。
                stopRuntime(target)
                if (held) mutate(sessionId) { it.copy(held = true) }
                return
            }
            settleTurn(sessionId, held)
        } finally {
            stoppingTurns -= sessionId
        }
    }

    /** 一个会话的回合被取消后的本地收尾（只这一会话）：清卡片、记 StopSummary、落 app/stopped、置 idle/held。 */
    private suspend fun settleTurn(sessionId: String, held: Boolean) {
        canceledTurns += sessionId
        cancelPendingOne(flowOf(sessionId).value)
        // A cancel can interrupt a batch of outward actions: record a deterministic account of
        // what already took effect before closing the turn, so the user does not have to dig
        // through the trajectory or repeat completed work on "continue".
        val summary = runCatching {
            StopSummary.fromEvents(
                dao.events(sessionId).takeLast(300).map { StopSummary.Event(it.seq, it.type, it.json) },
                riskOf = { capabilities.descriptor(it)?.risk },
            ).summary
        }.getOrNull()
        dao.setRunning(sessionId, false)
        autoContinued.remove(sessionId)
        appendLocal(sessionId, "app/stopped", if (summary.isNullOrBlank()) JsonObject(emptyMap())
            else buildJsonObject { put("summary", summary) })
        mutate(sessionId) { it.idle().copy(held = held) }
    }

    /** 继续一个被持有的会话：清除 held，用现有的 USER_CONTINUE 提示词重开回合（保留部分输出）。 */
    suspend fun resume(sessionId: String) {
        if (!flowOf(sessionId).value.held) return
        mutate(sessionId) { it.copy(held = false) }
        continueTask(sessionId)
    }

    /** Stops any active runs on remote [hostId] before editing/deleting that host entry (#51). */
    suspend fun stopHost(hostId: String) {
        remotes.existing(hostId)?.let { stopRuntime(it) }
    }

    /**
     * Restarts the engine (Doctor, an API key change). Same as [stop] for the runs it kills: they
     * end as stopped, with their cards and queues cleared; the next prompt starts the new engine.
     * Every caller that kills the engine must come through here (or [stop]), never
     * EngineManager.stop() directly: a deliberate exit sends no `session.status` for the aborted turns.
     */
    suspend fun restartEngine() = stopEngine()

    private suspend fun stopEngine() = stopRuntime(engine)

    private suspend fun stopRuntime(target: SdkEngine) {
        val running = states.values.map { it.value }.filter { it.running && it.hostId == target.hostId }.map { it.sessionId }.toSet()
        val key = runtimeKey(target)
        stoppingRuntimes += key
        try { target.stop() } finally { stoppingRuntimes -= key }
        cancelPending(target.hostId)
        // 整运行时停止：每个运行中的会话按同一个收尾落 StopSummary / app/stopped（见 settleTurn）。
        running.forEach { id -> settleTurn(id, held = false) }
    }

    /**
     * The engine generation ended: answer every pending card (their handler coroutines were
     * cancelled by the teardown already, see EngineCalls) and clear what any session still shows.
     */
    private suspend fun cancelPending(hostId: String?) {
        // Only the cards of that runtime's conversations (#51: another runtime's runs go on).
        states.values.map { it.value }.filter { it.hostId == hostId }.forEach { cancelPendingOne(it) }
    }

    /** 一个会话的待答卡片全作废（fail-closed）：取消该会话回合时只清它，不动其它会话。 */
    private suspend fun cancelPendingOne(s: SessionLive) {
        // F-2 / G-1: followers hold no card but still await their own deferred. Invalidate their
        // units so every pending member is rejected (fail-closed), not just the visible leader.
        approvalUnits.invalidate(s.sessionId).forEach { (rk, ro) -> approvals[rk]?.complete(ro) }
        s.approvals.forEach { clearRatify(it.requestKey); approvals[it.requestKey]?.complete(ApprovalOutcome.Reject) }
        s.questions.forEach { questions[it.requestKey]?.completeExceptionally(JsonRpcException(-32000, "cancelled")) }
        s.permissions.forEach { permissions[it.requestKey]?.complete(false) }
        s.takeovers.forEach { takeovers[it.requestKey]?.complete(TakeoverAnswer.Abort) }
        if (s.hasPendingRequest || s.waitingForUnlock) {
            mutate(s.sessionId) { it.withoutAnyPending().copy(waitingForUnlock = false) }
        }
        clearDraft(s.sessionId)
    }

    // ---- session management ----------------------------------------------------------------------

    suspend fun rename(sessionId: String, title: String) { dao.setTitle(sessionId, title); mutate(sessionId) { it.copy(title = title) } }

    /**
     * The user's own title (侧栏 → 重命名): recorded as `app/title`, so an automatic title (#89) never
     * replaces it, and pinned in a running engine (`android/session/title`) so a title call still
     * waiting for the first reply is dropped there too.
     */
    suspend fun renameByUser(sessionId: String, title: String) {
        titleLock.withLock {
            appendLocal(sessionId, USER_TITLE, buildJsonObject { put("title", title) })
            rename(sessionId, title)
        }
        if (flowOf(sessionId).value.hostId == null) engine.sdkIfReady()?.let { sdk ->
            runCatching { sdk.request("android/session/title", buildJsonObject { put("sessionId", sessionId); put("title", title) }) }
                .onFailure { android.util.Log.i(TAG, "android/session/title: ${it.message}") }
        }
    }

    /** An engine `session/title` (dsh's fallback from the first words, then the model's title, #89): taken unless the user named the conversation. */
    private suspend fun onEngineTitle(sessionId: String, title: String) = titleLock.withLock {
        if (flowOf(sessionId).value.events.any { it.type == USER_TITLE }) return@withLock
        rename(sessionId, title)
    }
    suspend fun setPinned(sessionId: String, pinned: Boolean) = dao.setPinned(sessionId, pinned)
    suspend fun setArchived(sessionId: String, archived: Boolean) = dao.setArchived(sessionId, archived)
    /** 免打扰: no notification when its turns finish (cards that wait for the user still notify, see SessionNotices). */
    suspend fun setMuted(sessionId: String, muted: Boolean) {
        dao.setMuted(sessionId, muted)
        if (muted) Notifications.cancelSession(context, sessionId)
    }
    suspend fun setPreset(sessionId: String, preset: PermissionPreset) {
        // Preset changes are rare and user-initiated; the stack pins down any other caller.
        android.util.Log.i(TAG, "session $sessionId preset -> ${preset.id}", Throwable("setPreset caller"))
        if (dao.get(sessionId) != null) dao.setPreset(sessionId, preset.id)
        // Read-only cannot coexist with the per-session full-capability switch: clear it so switching
        // back to Full later never resurrects a forgotten grant.
        mutate(sessionId) { it.copy(preset = preset, fullCapabilityOverride = if (preset == PermissionPreset.ReadOnly) false else it.fullCapabilityOverride) }
        // A remote conversation's mode is applied here, in [approve] (#51).
        if (flowOf(sessionId).value.hostId == null) engine.sdkIfReady()?.let { sendPreset(it, sessionId, preset) }
    }

    /**
     * Per-conversation full capability for the free-form shell/ADB/Termux channels (runtime only;
     * resets after an app restart). It only changes whether those channels follow the current
     * permission preset; they still never get a session grant and dangerous/outward calls still ask.
     */
    suspend fun setFullCapability(sessionId: String, on: Boolean?) {
        if (on == true && flowOf(sessionId).value.preset == PermissionPreset.ReadOnly) return
        mutate(sessionId) { it.copy(fullCapabilityOverride = on) }
    }

    /**
     * The conversation's working directory (#76, 工作目录): dsh's per-session directory
     * (`session/working-directory/set`), kept in the session's log, so later turns and engine restarts
     * keep it. A conversation the engine does not have yet gets it right before its first prompt.
     */
    suspend fun setWorkingDirectory(sessionId: String, path: String): Result<Unit> = runCatching {
        if (flowOf(sessionId).value.events.none { it.seq >= 0 }) {
            _pendingWorkingDirectories.update { it + (sessionId to path) }
            return@runCatching
        }
        val sdk = engine.sdk(engine.sessionRoute(runModel(sessionId)))
        engine.markSessionOpened()
        val gen = engine.generation
        if (resumedIn[sessionId] != gen) {
            check(resume(sdk, sessionId)) { "session/resume failed" }
            resumedIn[sessionId] = gen
        }
        sdk.request("session/working-directory/set", buildJsonObject { put("sessionId", sessionId); put("path", path) })
    }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it; android.util.Log.w(TAG, "working directory of $sessionId", it) }.map { }

    /** The conversation's working directory (pending or logged) when it cannot be used now, and why (#92). */
    private suspend fun workingDirectoryProblem(sessionId: String): Pair<String, Workspace.Unavailable>? {
        val path = _pendingWorkingDirectories.value[sessionId]
            ?: flowOf(sessionId).value.events.lastOrNull { it.type in WORKDIR_RECORDS }?.data?.s("cwd") ?: return null
        return Workspace.unavailable(path) { java.io.File(it).isDirectory }?.let { path to it }
    }

    /** Kept when it fails (e.g. #57: the session exists but is not open yet), so the retry after the resume sends it. */
    private suspend fun sendPendingWorkingDirectory(sdk: JsonRpcPeer, sessionId: String) {
        val path = _pendingWorkingDirectories.value[sessionId] ?: return
        runCatching { sdk.request("session/working-directory/set", buildJsonObject { put("sessionId", sessionId); put("path", path) }) }
            .onSuccess { _pendingWorkingDirectories.update { it - sessionId } }
            .onFailure { android.util.Log.w(TAG, "session/working-directory/set before the first prompt of $sessionId", it) }
    }

    /**
     * P0′-SEC T0-5: fail closed if the engine does not accept the conversation's permission preset.
     * The native approval gate trusts the engine to enforce the same preset; if the sync is lost
     * (new engine generation, dropped request, remote dsh without the Android extension), the app
     * must stop the turn rather than continue with an engine that thinks it has full access.
     * Returns false on failure so callers can abort the prompt.
     */
    private suspend fun sendPreset(sdk: JsonRpcPeer, sessionId: String, preset: PermissionPreset): Boolean {
        repeat(PermissionPresetSync.ATTEMPTS) { attempt ->
            val result = runCatching {
                sdk.request("android/session/permission", buildJsonObject { put("sessionId", sessionId); put("preset", preset.id) })
            }
            if (result.isSuccess) return true
            val error = result.exceptionOrNull()!!
            if (error is kotlinx.coroutines.CancellationException) throw error
            android.util.Log.w(TAG, "android/session/permission failed (attempt ${attempt + 1}/${PermissionPresetSync.ATTEMPTS})", error)
            if (!PermissionPresetSync.shouldRetry(error)) return false
            if (attempt + 1 < PermissionPresetSync.ATTEMPTS) delay(PermissionPresetSync.RETRY_BASE_MS * (attempt + 1))
        }
        return false
    }

    /**
     * Picks the session mode of a conversation that has not started yet (see [SessionLive.modeChangeable]);
     * also applies the mode's permission preset (the settings default when it has none). The user can
     * still change the permission afterwards. Returns false when the conversation is locked.
     */
    suspend fun setMode(sessionId: String, modeId: String): Boolean {
        val live = flowOf(sessionId).value
        if (!live.modeChangeable) return false
        val st = settings.current()
        val mode = st.mode(modeId)
        android.util.Log.i(TAG, "session $sessionId mode -> ${mode.id}")
        mutate(sessionId) { it.copy(modeId = mode.id.takeUnless { mode.isDefault }) }
        setPreset(sessionId, mode.presetOrNull ?: st.defaultPreset)
        return true
    }

    /**
     * Whether the conversation's mode offers device tools of [group] (CapabilityHub's backstop; the
     * engine already hides them). Rule steps without a session and unknown sessions are not limited.
     */
    suspend fun modeAllowsGroup(sessionId: String, group: io.github.jackwener.dsh.core.model.ToolGroup): Boolean {
        if (sessionId.isEmpty()) return true
        val modeId = flowOf(sessionId).value.modeId ?: return true
        return settings.current().mode(modeId).allowsGroup(group)
    }

    private suspend fun sendMode(sdk: JsonRpcPeer, sessionId: String, modeId: String?) {
        val mode = settings.current().mode(modeId)
        runCatching {
            sdk.request("android/session/mode", buildJsonObject {
                put("sessionId", sessionId)
                put("mode", mode.payload(io.github.jackwener.dsh.core.model.modeDisplayName(context, mode)))
            })
        }.onFailure { android.util.Log.w(TAG, "android/session/mode failed", it) }
    }

    /**
     * The model [sessionId] runs its next prompt on (#53): its own, or the default. A model of its own that
     * is no longer available (provider removed or disabled, model dropped, a plugin's route gone) is replaced
     * by the default, which the composer announced (ResolvedModel.fellBack). The engine's directory decides
     * about routes the app has no provider entry for, and says "unknown" (never "gone") until it answered.
     */
    private suspend fun runModel(sessionId: String): SessionModel {
        val st = settings.current()
        val r = SessionModels.resolve(flowOf(sessionId).value.model, st, engine.catalog(st))
        if (r.fellBack) {
            android.util.Log.i(TAG, "session $sessionId: its model is gone; using the default ${r.selection}")
            setModel(sessionId, r.selection)
        }
        return r.selection
    }

    /**
     * The composer changed the conversation's model (#53). A new conversation keeps it until its row is
     * written; a running one gets it at once: the engine routes the turn's next model request with it.
     */
    suspend fun setModel(sessionId: String, m: SessionModel) {
        android.util.Log.i(TAG, "session $sessionId model -> $m")
        if (dao.get(sessionId) != null) dao.setModel(sessionId, m.provider, m.model, m.effort)
        mutate(sessionId) { it.copy(model = m) }
        val live = flowOf(sessionId).value
        val sdk = engine.sdkIfReady()
        val st = settings.current()
        if (sdk != null && live.hostId == null && live.running && !live.startingEngine && resumedIn[sessionId] == engine.generation &&
            SessionModels.available(m, st, engine.catalog(st))) {
            runCatching { sendModel(sdk, sessionId, engine.sessionRoute(m)) }.onFailure { android.util.Log.w(TAG, "model switch of running $sessionId refused", it) }
        }
    }

    /**
     * The conversation's model route (`android/session/model`, ENGINE-CONTRACT §2), before each prompt and
     * when it changes during a run. A refused route fails the prompt ([SessionModelRefused]); an engine
     * without the method keeps the default route.
     */
    private suspend fun sendModel(sdk: JsonRpcPeer, sessionId: String, route: io.github.jackwener.dsh.core.engine.EngineRoute) {
        try {
            sdk.request("android/session/model", buildJsonObject {
                put("sessionId", sessionId)
                put("provider", route.provider)
                put("model", route.model)
                if (route.effort.isNotEmpty()) put("reasoningEffort", route.effort)
            })
        } catch (e: JsonRpcException) {
            if (e.message?.contains("unknown DeepSeek Harness SDK runtime method") == true) {
                android.util.Log.w(TAG, "android/session/model unsupported by this engine: ${e.message}")
                return
            }
            val label = settings.current().providers.firstOrNull { it.id == route.provider }?.name?.let { "$it / ${route.model}" } ?: route.model
            throw SessionModelRefused(label, e.message ?: "", e)
        }
    }

    suspend fun delete(sessionId: String) {
        val descendants = mutableListOf<String>()
        var level = listOf(sessionId)
        repeat(8) {
            level = level.flatMap { dao.children(it) }.map { it.id }.ifEmpty { return@repeat }
            descendants += level
        }
        (descendants + sessionId).forEach { id ->
            deletedIds += id
            // 会话删除即清理该会话的私有 SAF 根（Session/Turn），全局根不动。
            safRootsStore.get().revokeSession(id)
            sessionGrants.revokeSession(id)
            intentGrants.revokeSession(id)
            bindings.forgetSession(id)
            if (id == sessionId) _grantsRevision.update { it + 1 }
            dao.delete(id); dao.deleteEvents(id); dao.deleteSearch(id); states.remove(id); clearDraft(id)
            QueuePersistence.clear(context, id)
            resumedIn.remove(id); logSeqs.forget(id)
        }
        ShotStore.deleteSession(context, sessionId)
        _status.update { it - sessionId }
        PanelSession.forget(context, sessionId)
        updateWakeLock()
        _deleted.emit(sessionId)
    }

    /** A remote host entry was deleted (#51): its conversations go from this phone (the computer keeps its own logs). */
    suspend fun deleteHostConversations(hostId: String) {
        dao.idsOfHost(hostId).forEach { id -> if (dao.get(id)?.parentId == null) delete(id) }
    }

    // ---- edit / retry / fork (#2) ----------------------------------------------------------------

    /** Conversations a fork is being made from (one at a time each: a second tap does nothing). */
    private val forking = ConcurrentHashMap.newKeySet<String>()

    /**
     * 编辑 / 重试 (#2): a new conversation that is [sessionId] up to the turn [messageId] opened (dsh's fork,
     * see [ForkKind]), which then sends [text] as its next message, with [kept] (the original message's
     * attachments, by their dsh reference) and [images] (newly attached). [show] gets the conversation
     * to show: the new one at once, the source again when the fork fails (said in a toast; an edited
     * text goes back into the source's composer). Refused while the source runs.
     */
    suspend fun resend(sessionId: String, messageId: String, kind: ForkKind, text: String, images: List<Pair<String, String>>,
                       kept: List<JsonObject>, show: (String) -> Unit): Boolean {
        val child = branch(sessionId, messageId, kind, show)
        if (child == null) {
            if (kind == ForkKind.Edit && text.isNotBlank()) mutate(sessionId) { it.copy(restoredDraft = listOfNotNull(it.restoredDraft, text).joinToString("\n\n")) }
            return false
        }
        prompt(child, text, images = images, attachments = kept)
        return true
    }

    /** 从这里分叉 (#2): a new conversation with [sessionId]'s log up to the end of a turn (before [nextMessageId]; null: all of it). */
    suspend fun fork(sessionId: String, nextMessageId: String?, show: (String) -> Unit): Boolean {
        val child = branch(sessionId, nextMessageId, ForkKind.Fork, show) ?: return false
        mutate(child) { it.idle() }
        if (!hasRunning(null)) engine.scheduleIdleShutdown()
        return true
    }

    /**
     * Makes the fork: the new conversation's row and its copy of the source's log before the cut ([Forks.cut]),
     * shown at once as waiting for the engine, then the engine's own fork of the session (`android/session/fork`,
     * ENGINE-CONTRACT §2). The source is resumed first when an earlier engine process had it open (dsh migrates
     * and repairs a stored log on resume). The engine's closers of a turn cut in the middle are logged after
     * the copy. Returns the new id, or null (the new conversation is discarded).
     */
    private suspend fun branch(sessionId: String, beforeMessageId: String?, kind: ForkKind, show: (String) -> Unit): String? {
        val source = flowOf(sessionId).value
        if (source.running) { toast(context.getString(R.string.fork_busy)); return null }
        // android/session/fork is plugin-guard's: a computer's stock dsh cannot fork (#51; the UI offers none there).
        if (source.hostId != null) { toast(context.getString(R.string.fork_failed, context.getString(R.string.remote_fork_unsupported))); return null }
        val row = dao.get(sessionId)
        val cut = Forks.cut(source.events, beforeMessageId)
        if (row == null || cut == null) { toast(context.getString(R.string.fork_failed, "message not found")); return null }
        if (!forking.add(sessionId)) return null
        val child = newSessionId()
        try {
            val now = System.currentTimeMillis()
            val copied = source.events.subList(0, cut).toList()
            dao.upsert(row.copy(id = child, title = if (kind == ForkKind.Fork) context.getString(R.string.fork_title, row.title) else row.title,
                createdAt = now, updatedAt = now, ruleId = null, running = false, parentId = null, archived = false, unread = false,
                pinned = row.pinned && kind.replacesSource, forkOf = sessionId, forkKind = kind.id))
            dao.insertEvents(copied.map { EventEntity(child, it.seq, it.type, it.data.toString(), it.time) })
            indexEvents(child, copied)
            withContext(Dispatchers.IO) { ShotStore.copySession(context, sessionId, child) }
            ownedRoots += child
            mutate(child) { it.copy(running = true, startingEngine = true, runStartedAt = now) }
            show(child)
            val closers = try {
                engineFork(sessionId, child, beforeMessageId, inherits = copied.any { it.seq >= 0 })
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w(TAG, "fork of $sessionId failed", e)
                val stillViewingChild = isViewed(child)
                discard(child)
                if (stillViewingChild) show(sessionId)
                toast(context.getString(R.string.fork_failed, (e as? NoCredentialsException)?.let { context.getString(R.string.err_no_key) } ?: e.message ?: e.javaClass.simpleName))
                return null
            }
            var seq = (copied.maxOfOrNull { it.seq } ?: -1L).coerceAtLeast(-1L)
            closers.forEach { c ->
                val type = c.s("type") ?: return@forEach
                if (type in UNLOGGED) return@forEach
                seq = maxOf(c.l("seq") ?: (seq + 1L), seq + 1L)
                val e = LoggedEvent(seq, type, c.l("time") ?: now, c.o("data") ?: JsonObject(emptyMap()))
                dao.insertEvent(EventEntity(child, e.seq, e.type, e.data.toString(), e.time))
                indexEvent(child, e.seq, e.type, e.data)
                mutate(child) { s -> s.copy(events = s.events + e) }
            }
            android.util.Log.i(TAG, "session $sessionId forked (${kind.id}) into $child: ${copied.size} events, ${closers.size} closers")
            return child
        } finally {
            forking.remove(sessionId)
        }
    }

    /** The engine side of [branch]; nothing to do when the kept part never reached the engine. Returns the closers. */
    private suspend fun engineFork(sessionId: String, child: String, beforeMessageId: String?, inherits: Boolean): List<JsonObject> {
        if (!inherits) return emptyList()
        engine.cancelIdleShutdown()
        val sdk = engine.sdk(engine.sessionRoute(runModel(sessionId)))
        engine.markSessionOpened()
        val gen = engine.generation
        if (resumedIn[sessionId] != gen && resume(sdk, sessionId)) resumedIn[sessionId] = gen
        val result = sdk.request("android/session/fork", buildJsonObject {
            put("sessionId", sessionId)
            put("childSessionId", child)
            beforeMessageId?.let { put("beforeMessageId", it) }
        }) as? JsonObject
        return result?.a("closers")?.mapNotNull { it as? JsonObject }.orEmpty()
    }

    /** A1: keeps message_fts in step with a newly logged event (see SearchIndex.entry / removalRange). */
    private suspend fun indexEvent(sessionId: String, seq: Long, type: String, data: JsonObject) {
        SearchIndex.entry(sessionId, seq, type, data)?.let { dao.insertSearch(it.sessionId, it.seq, it.tokens, it.text) }
        // An empty replace marker took back a span of the surface. Only user/assistant messages are
        // indexed, so deleting the whole seq range is exact and avoids re-reading the event log.
        SearchIndex.removalRange(type, data)?.let { dao.deleteSearchRange(sessionId, it.first, it.last) }
    }

    private suspend fun indexEvents(sessionId: String, events: List<LoggedEvent>) {
        // Forked histories can contain empty replace markers of their own: index what survives them.
        val entries = SearchIndex.entriesFor(sessionId, events.map { SearchIndex.IndexedEvent(it.seq, it.type, it.data) })
        for (e in entries) dao.insertSearch(e.sessionId, e.seq, e.tokens, e.text)
    }

    /** A fork that failed: its conversation goes away without a trace (never shown in the list). */
    private suspend fun discard(child: String) {
        deletedIds += child
        dao.delete(child); dao.deleteEvents(child); dao.deleteSearch(child)
        ShotStore.deleteSession(context, child)
        states.remove(child); clearDraft(child); QueuePersistence.clear(context, child); ownedRoots -= child
        _status.update { it - child }
    }

    private suspend fun toast(text: String) = withContext(Dispatchers.Main) {
        android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
    }

    // ---- SDK callbacks ---------------------------------------------------------------------------

    /** Maps a dsh event seq to its log seq (see [LogSeqs]); the log's newest seq is read only when a generation starts. */
    private suspend fun logSeq(sessionId: String, gen: Int, seq: Long): Long =
        logSeqs.mapped(sessionId, gen, seq) ?: logSeqs.start(sessionId, gen, seq, flowOf(sessionId).value.events.maxOfOrNull { it.seq } ?: -1L).also { mapped ->
            if (mapped != seq) android.util.Log.i(TAG, "session $sessionId gen $gen: engine seq $seq was already logged; logging from $mapped")
        }

    /** A notification of [source]'s generation [gen] (the embedded engine, or a computer's dsh, #51). */
    suspend fun onNotification(method: String, params: JsonObject, gen: Int, source: SdkEngine = engine) {
        // Plugins, commands and panels are the phone engine's (a computer's dsh has no android-extensions row).
        if (method.startsWith("android.ext.")) { if (source === engine) extensions.get().onNotification(method, params); return }
        if (method == "subagent.started") {
            val parent = params.s("parentSessionId") ?: return
            val child = params.s("childSessionId") ?: return
            if (dao.get(child) == null) {
                val now = System.currentTimeMillis()
                dao.upsert(SessionEntity(child, "", now, now, ruleIdOfSession(parent), parentId = parent, hostId = source.hostId))
            }
            return
        }
        if (method == "user-question.cancelled") { params.s("requestId")?.let(::cancelQuestion); return }
        val sessionId = params.s("sessionId") ?: return
        if (sessionId in deletedIds) return
        when (method) {
            "assistant/live-chunk" -> {
                // Transient preview of the running model attempt (plugin-guard bridges dsh's
                // agent/assistant-stream). Never logged; cleared when the durable settlement arrives.
                if (gen <= source.retiredGeneration) return
                val frame = params.o("frame") ?: return
                val attemptId = frame.s("attemptId") ?: return
                val kind = frame.s("type") ?: return
                when (kind) {
                    "start" -> draftOf(sessionId).value = LiveDraft(attemptId)
                    "chunk" -> {
                        val chunk = frame.o("chunk") ?: return
                        val d = draftOf(sessionId)
                        d.value = (d.value?.takeIf { it.attemptId == attemptId } ?: LiveDraft(attemptId))
                            .append(chunk, frame.i("index") ?: 0)
                    }
                }
            }
            "session.event" -> {
                val event = params.o("event") ?: return
                val type = event.s("type") ?: return
                val engineSeq = event.l("seq") ?: return
                val seq = logSeq(sessionId, gen, engineSeq)
                val time = event.l("time") ?: System.currentTimeMillis()
                if (type in UNLOGGED) return
                // A replace names engine seqs: kept in log seqs, like the events it covers (LogSeqs).
                val op = event["surfaceOp"].let { o -> if (o is JsonObject && seq != engineSeq) Surface.shifted(o, seq - engineSeq) else o }
                val data = slim(type, event.o("data") ?: JsonObject(emptyMap())).let { d ->
                    // Keep a non-append surfaceOp (the pruner's `replace` of an old tool result): it is not a new result.
                    if (op == null || (op is JsonPrimitive && op.contentOrNull == "append")) d else JsonObject(d + (SURFACE_OP_KEY to op))
                }
                if (dao.get(sessionId) != null) {
                    dao.insertEvent(EventEntity(sessionId, seq, type, data.toString(), time))
                    indexEvent(sessionId, seq, type, data)
                } else if (source.androidExtensions) noteBackgroundSession(sessionId)
                val logged = LoggedEvent(seq, type, time, data)
                mutate(sessionId) { s -> if (s.events.any { it.seq == seq }) s else s.copy(events = s.events + logged).withLogged(logged) }
                if (type in LIVE_DRAFT_CLEARS) clearDraft(sessionId)
                if (type == "session/title") data.s("title")?.let { onEngineTitle(sessionId, it) }
                if (type == "assistant/message" || type == "assistant/attempt") recordUsage(data)
                when (type) {
                    "tool/call" -> Feedback.play(Feedback.Cue.Step)
                    // A stop the user asked for is its own feedback; only a real ending speaks.
                    "turn/end" -> when (data.o("reason")?.s("kind")) {
                        "completed", "max-tokens" -> Feedback.play(Feedback.Cue.Done)
                        "error" -> Feedback.play(Feedback.Cue.Error)
                    }
                }
            }
            "session.status" -> {
                // A torn-down generation's status (its tail drained after the loss) is not this run's.
                if (gen <= source.retiredGeneration) return
                val running = params.s("status") == "running"
                // A repeated idle while the session waits for the network must not end (or re-arm) the wait.
                if (!running && flowOf(sessionId).value.waitingForNetwork) return
                dao.setRunning(sessionId, running)
                mutate(sessionId) { it.copy(running = running, startingEngine = false, runStartedAt = if (running) (it.runStartedAt ?: System.currentTimeMillis()) else null) }
                if (running) Feedback.play(Feedback.Cue.Start)
                if (!running) clearDraft(sessionId)
                if (!running) onTurnFinished(sessionId)
            }
        }
    }

    @Volatile private var backgroundSeen = false

    /** A plugin's background session ran ([SessionVisibility]): 设置 → 扩展 may suggest 引擎常驻 (#52). Stored once. */
    private suspend fun noteBackgroundSession(sessionId: String) {
        if (backgroundSeen || ruleIdOfSession(sessionId) != null) return
        backgroundSeen = true
        if (!settings.current().pluginBackgroundSeen) runCatching { settings.setPluginBackgroundSeen() }
    }

    /**
     * Drops the bulky model stream from assistant events, keeping its first-token time and (for a
     * failed `assistant/attempt`, whose usage exists only in the stream) its last usage report.
     */
    private fun slim(type: String, data: JsonObject): JsonObject {
        if (type != "assistant/message" && type != "assistant/attempt") return data
        val stream = data["stream"] as? JsonArray ?: return data
        val first = stream.mapNotNull { (it as? JsonObject)?.l("time0") }.minOrNull()
        val usage = if (data["usage"] != null) null else stream.mapNotNull { r ->
            (r as? JsonObject)?.o("chunk")?.takeIf { it.s("type") == "usage" }?.o("usage")
        }.lastOrNull()
        return JsonObject(data.filterKeys { it != "stream" } +
            (if (first != null) mapOf("firstTokenTime" to JsonPrimitive(first)) else emptyMap()) +
            (if (usage != null) mapOf("usage" to usage) else emptyMap()))
    }

    suspend fun onServerRequest(method: String, params: JsonObject): JsonElement = when (method) {
        "approval/request" -> buildJsonObject { put("outcome", approve(params)) }
        "user-question/ask" -> ask(params)
        else -> throw JsonRpcException(-32601, "unsupported $method")
    }

    /**
     * C3：执行点记录。审批层只管"能不能做"，这里补"做完没有"——同一次调用与审批记录共享
     * `callId`（规则 Steps 直调没有审批记录，也照记执行结果）。只写元数据：工具名、调用 id、
     * 来源、结果；不写参数、不写返回内容。写失败不影响工具结果（账本是最佳努力本地证据）。
     */
    suspend fun auditExecution(sessionId: String, tool: String, callId: String?, result: String,
                               source: String, ruleId: String?, preset: String, argsDigest: String? = null,
                               effectCode: String? = null, channel: String? = null) {
        if (sessionId.isEmpty()) return
        try {
            appendLocal(sessionId, ApprovalAudit.TYPE, ApprovalAudit.record(
                tool = tool,
                scope = ApprovalAudit.SCOPE_EXECUTION,
                result = result,
                preset = preset,
                callId = callId,
                stage = ApprovalAudit.STAGE_EXECUTE,
                source = source,
                ruleId = ruleId,
                argsDigest = argsDigest,
                channel = channel,
                effectCode = effectCode,
            ), forcePersist = true)
        } catch (t: Throwable) {
            if (t is kotlinx.coroutines.CancellationException) throw t
            android.util.Log.w(TAG, "audit execution write failed for $tool/$sessionId", t)
        }
    }

    private suspend fun approve(p: JsonObject): String {
        // Approvals belong to the root conversation. dsh sends them for root sessions only (a subagent's
        // approval policy is pinned to `never`); a child id would resolve to its root here.
        val sessionId = rootOf(p.s("sessionId") ?: return "rejected")
        val tool = p.s("toolName") ?: return "rejected"
        // A malformed request (no sessionId or no toolName) returns before the ledger exists: there
        // is no session to attribute the record to. Every well-formed decision below is recorded.
        val ruleId = ruleIdOfSession(sessionId)
        val callId = p.s("callId")
        // Arguments recorded by the engine for this call drive the approval card and its semantic
        // projection. The projection digest is the "what the user saw" half of the C5 double binding;
        // the engine's argsDigest is the "what will execute" half (paired by callId in the ledger).
        val args = p.s("arguments") ?: callArguments(sessionId, p.s("sessionId"), callId)
        val argsDigest = p.s("argsDigest")
        val argsObj = runCatching { RpcJson.parseToJsonElement(args.orEmpty()) as? JsonObject }.getOrNull()
        val descriptor = capabilities.descriptor(tool)
        val live = flowOf(sessionId).value
        val outward = isOutward(sessionId, tool, args)
        val scope = ScopeKey.derive(tool, args, externalRoot)
        val fullCapability = live.fullCapabilityOverride ?: settings.current().defaultFullCapability
        val targetFrame = if (tool == "screen_tap") {
            val node = (argsObj?.get("node") as? JsonPrimitive)?.contentOrNull
            val display = if ((argsObj?.get("screen") as? JsonPrimitive)?.contentOrNull == "main") 0
                else capabilities.displayOf(sessionId) ?: 0
            node?.let { capabilities.screenTarget(sessionId, display, it) }
        } else null
        val ctx = ApprovalContext.build(
            tool = tool,
            args = args,
            descriptor = descriptor,
            outward = outward,
            scope = scope,
            untrusted = live.untrustedSinceUser,
            fullCapability = fullCapability,
            dispatchedArgsDigest = argsDigest,
            boundAt = System.currentTimeMillis(),
            targetFrame = targetFrame,
        )
        val nodeId = (argsObj?.get("node") as? JsonPrimitive)?.contentOrNull
        val screenTrustKey = if (tool == "screen_tap" && targetFrame != null && nodeId != null &&
            ctx.target?.level == ScreenTargetPolicy.Level.NAVIGATION &&
            ctx.risk != Risk.dangerous && !ctx.outward && !ctx.unrestricted && !ctx.presetOnce) {
            val (frame, element) = targetFrame
            listOf(frame.packageName.orEmpty(), frame.fingerprint.toString(), nodeId, element.identity, ctx.intent.digest())
                .joinToString("|")
        } else null
        val screenTargetTrusted = screenTrustKey != null && live.screenTrusted[screenTrustKey] == live.untrustedEpoch
        // P1′-SEC 批次2: every decision writes exactly one `app/audit` record (local, append-only,
        // never uploaded). Metadata only — never the call arguments or the model's reason, so a
        // credential or a privacy path cannot leak through the ledger. `scope` says how the call
        // was allowed, `stage` is "approve" (the execution-point verdict is a separate record).
        // The ledger is best-effort local evidence, not the authorization decision itself. A Room
        // failure must not turn an already-made approval into -32603 (the engine would get no outcome),
        // so write failures are logged and reported as false. Callers that persist an authorization
        // (AllowSession) use that result to keep the grant consistent with its ledger entry.
        suspend fun audit(scope: String, result: String, risk: Risk?, outward: Boolean?, preset: String,
                          source: String = ApprovalAudit.SOURCE_ENGINE, ruleId: String? = null,
                          rejectReason: String? = null, intentDigest: String? = null): Boolean = try {
            appendLocal(sessionId, ApprovalAudit.TYPE, ApprovalAudit.record(
                tool = tool,
                scope = scope,
                result = result,
                preset = preset,
                risk = risk?.name,
                outward = outward,
                callId = callId,
                source = source,
                ruleId = ruleId,
                argsDigest = argsDigest,
                displayedIntentDigest = ctx.consent.displayedIntentDigest,
                bindingMethod = ctx.consent.bindingMethod,
                finalitySink = ctx.finalitySink,
                channel = ctx.descriptor?.channel?.id,
                untrusted = ctx.untrusted,
                unrestricted = ctx.unrestricted,
                fullCapability = ctx.fullCapability,
                contentSource = ctx.contentSource,
                rejectReason = rejectReason,
                intentDigest = intentDigest,
            ), forcePersist = true)
        } catch (t: Throwable) {
            // A cancelled approval (engine exiting mid-write) must propagate cancellation, not be
            // turned into an ordinary result; every other write failure is a non-fatal ledger miss.
            if (t is kotlinx.coroutines.CancellationException) throw t
            android.util.Log.w(TAG, "audit write failed for $tool/$sessionId", t)
            false
        }
        // every allowed decision carries the arguments digest the engine approved (when the
        // engine sends one), so the execution point can refuse a call whose arguments differ.
        suspend fun bindApproved() {
            val cid = callId ?: return
            val gen = engineOf(flowOf(sessionId).value.hostId).generation
            bindings.expect(
                sessionId, cid, tool, argsDigest, gen, System.currentTimeMillis(),
                ctx.consent, ctx.localArgsDigest,
            )
        }
        if (ruleId != null) {
            // Unattended: never prompt; allow only what the rule's owner approved. Automation writes
            // mint new unattended authority, so even a whitelisted rule cannot grant them.
            val spec = rules.get(ruleId)?.let { RpcJson.decodeFromString(RuleSpec.serializer(), it.specJson) }
            val allowed = spec != null && tool in spec.allowedTools &&
                PermissionGate.unattendedAllows(tool, ctx.risk) && !ctx.onceOnly
            if (allowed) bindApproved()
            audit(ApprovalAudit.SCOPE_UNATTENDED, if (allowed) ApprovalAudit.RESULT_ALLOWED_ONCE else ApprovalAudit.RESULT_REJECTED, null, null, ruleId.toString(),
                source = ApprovalAudit.SOURCE_RULE_AGENT, ruleId = ruleId.toString())
            return if (allowed) "allowed-once" else "rejected"
        }
        if (sessionId in canceledTurns) {
            // The turn this approval belongs to was stopped: refuse it so nothing runs on its behalf.
            audit(ApprovalAudit.SCOPE_CARD, ApprovalAudit.RESULT_REJECTED, ctx.risk, ctx.outward, live.preset.id,
                rejectReason = "turn-stopped")
            return "rejected"
        }
        android.util.Log.i(TAG, "approval $tool (risk ${ctx.risk}, outward ${ctx.outward}, unrestricted ${ctx.unrestricted}) for $sessionId (from ${p.s("sessionId")}), preset ${live.preset.id}")
        val foreground = foregroundOf()
        val currentSettings = settings.current()
        val experienceOn = currentSettings.experienceEnabled
        // One decision table owns the layer precedence (preset > task grant > session grant > ratified call > card).
        // The side effects (audit, binding) stay here so every auto-allow leaves the same trace.
        // Task-scoped grant lookup reuses the same delegation predicate as the session grant: a call
        // that could never receive "always allow" cannot ride an earlier task grant either.
        val intentHit = if (ctx.canDelegate) intentGrants.allows(sessionId, ctx.scope) else null
        val gate = PermissionGate.decide(tool, PermissionGate.Query(
            preset = live.preset,
            risk = ctx.risk,
            outward = ctx.outward,
            presetOnce = ctx.presetOnce,
            unrestricted = ctx.unrestricted,
            unrestrictedOptIn = ctx.unrestrictedOptIn,
            canDelegate = ctx.canDelegate,
            // Evaluated lazily: Full/Ask preset fast paths never need a grant or ratified-call scan.
            sessionGranted = ctx.canDelegate && sessionGrants.allows(sessionId, ctx.scope) != null,
            intentGranted = intentHit != null,
            approvedCallMatched = experienceOn && ctx.canDelegate && !ctx.outward && ApprovedCalls.matches(
                currentSettings.approvedCalls, ctx, foreground,
                appVersion = io.github.jackwener.dsh.BuildConfig.VERSION_CODE,
            ),
            screenTargetTrusted = screenTargetTrusted,
        ))
        when (gate) {
            is PermissionGate.Decision.Allow -> {
                val scope = when (gate.source) {
                    PermissionGate.Source.PRESET -> ApprovalAudit.SCOPE_PRESET
                    PermissionGate.Source.INTENT_GRANT -> ApprovalAudit.SCOPE_INTENT_GRANT
                    PermissionGate.Source.SESSION_GRANT -> ApprovalAudit.SCOPE_SESSION_GRANT
                    PermissionGate.Source.APPROVED_CALL -> ApprovalAudit.SCOPE_APPROVED_CALL
                    PermissionGate.Source.TRUSTED_SCREEN_TARGET -> ApprovalAudit.SCOPE_APPROVED_CALL
                }
                audit(scope, ApprovalAudit.RESULT_ALLOWED_ONCE, ctx.risk, ctx.outward, live.preset.id,
                    intentDigest = intentHit?.takeIf { gate.source == PermissionGate.Source.INTENT_GRANT }?.digest)
                bindApproved()
                return "allowed-once"
            }
            PermissionGate.Decision.Reject -> {
                audit(ApprovalAudit.SCOPE_PRESET, ApprovalAudit.RESULT_REJECTED, ctx.risk, ctx.outward, live.preset.id)
                return "rejected"
            }
            PermissionGate.Decision.Card -> Unit
        }
        val key = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<ApprovalOutcome>()
        approvals[key] = deferred
        val canRatify = experienceOn && ctx.canDelegate && (ApprovedCalls.of(
            ctx, foreground, appVersion = io.github.jackwener.dsh.BuildConfig.VERSION_CODE,
        )?.let { ratifyCandidates[key] = it; true } ?: false)
        if (canRatify) ratifyPending[key] = RatifyPending(ctx, foreground, p.s("reason"))
        val denialHint = if (experienceOn) ExperiencePolicy.denialHint(memory.memoriesNow(), tool, foreground) else null
        // F-2 / G-1: merge only calls that are provably one user decision. approval/request carries no
        // batch id (params: sessionId/toolName/callId/reason), so scopeKey binds the tool and its exact
        // arguments AND the foreground app. Different arguments, a different foreground context,
        // dangerous tools, outward calls and missing args each keep their own card — merging by tool
        // name alone would pass a second call the user never saw (fail-open). Each request still
        // owns its deferred; the unit only carries the verdict.
        val unitEligible = ctx.canDelegate && !ctx.outward
        val scopeKey = if (unitEligible) "$tool\n$args\n${foreground.orEmpty()}" else key
        val arrival = approvalUnits.arrive(sessionId, scopeKey, key, unitEligible)

        // What "allow this kind for the task" covers: the anchor scope plus the sibling folder
        // writers that pass the tool-level guard. Computed once so the card's promise and the
        // minted grant cannot drift apart.
        val intentBundle = if (ctx.canDelegate) IntentScopes.bundle(ctx.scope, ::canBundleTool) else emptyList()

        // Every member records its own decision in the ledger; the unit only decides where it came from.
        suspend fun settle(outcome: ApprovalOutcome): String {
            android.util.Log.i(TAG, "approval $tool answered $outcome; preset now ${flowOf(sessionId).value.preset.id}")
            return when (outcome) {
                ApprovalOutcome.AllowOnce, ApprovalOutcome.RatifyAndAllowOnce -> {
                    audit(ApprovalAudit.SCOPE_CARD, ApprovalAudit.RESULT_ALLOWED_ONCE, ctx.risk, ctx.outward, flowOf(sessionId).value.preset.id)
                    bindApproved()
                    "allowed-once"
                }
                ApprovalOutcome.AllowSession -> {
                    // The card may have been shown before untrusted content entered the turn (or a
                    // projection/finality state changed): re-check the delegation predicate at the
                    // decision point, and never persist a grant the predicate no longer allows.
                    val delegateNow = ctx.canGrantSession(flowOf(sessionId).value.untrustedSinceUser)
                    // A persistent grant must have its ledger entry: if the audit write failed, degrade
                    // to a one-off allow instead of leaving an untraceable "always allow" grant. The
                    // current call is still allowed (no -32603); only the grant is withheld.
                    val recorded = audit(
                        ApprovalAudit.SCOPE_CARD,
                        if (delegateNow) ApprovalAudit.RESULT_ALLOW_SESSION else ApprovalAudit.RESULT_ALLOWED_ONCE,
                        ctx.risk, ctx.outward, flowOf(sessionId).value.preset.id,
                    )
                    if (delegateNow && recorded) sessionGrants.grant(sessionId, ctx.scope).also { _grantsRevision.update { it + 1 } }
                    bindApproved()
                    "allowed-once"
                }
                ApprovalOutcome.IntentGrant -> {
                    // Same re-check as AllowSession: the card may predate untrusted content, and a
                    // grant whose ledger entry failed to persist is withheld (the call still runs once).
                    val delegateNow = ctx.canGrantSession(flowOf(sessionId).value.untrustedSinceUser)
                    val recorded = audit(
                        if (delegateNow) ApprovalAudit.SCOPE_INTENT_GRANT else ApprovalAudit.SCOPE_CARD,
                        if (delegateNow) ApprovalAudit.RESULT_ALLOW_INTENT else ApprovalAudit.RESULT_ALLOWED_ONCE,
                        ctx.risk, ctx.outward, flowOf(sessionId).value.preset.id,
                        intentDigest = if (delegateNow) IntentScopes.digestOf(intentBundle) else null,
                    )
                    if (delegateNow && recorded) {
                        intentGrants.grant(sessionId, intentBundle)
                        _grantsRevision.update { it + 1 }
                    }
                    bindApproved()
                    "allowed-once"
                }
                ApprovalOutcome.Reject -> {
                    audit(ApprovalAudit.SCOPE_CARD, ApprovalAudit.RESULT_REJECTED, ctx.risk, ctx.outward, flowOf(sessionId).value.preset.id)
                    "rejected"
                }
                is ApprovalOutcome.RejectReason -> {
                    audit(ApprovalAudit.SCOPE_CARD, ApprovalAudit.RESULT_REJECTED, ctx.risk, ctx.outward,
                        flowOf(sessionId).value.preset.id, rejectReason = outcome.code.take(32))
                    "rejected"
                }
                is ApprovalOutcome.SelectedPlan -> {
                    val parsed = runCatching { RpcJson.parseToJsonElement(args.orEmpty()) as? JsonObject }.getOrNull()
                    val plan = parsed?.let { FileMovePlan.parse(it) }
                    val narrowed = plan?.narrowed(outcome.selected)
                    val valid = plan != null && narrowed != null && tool == "file_move" &&
                        outcome.selected.all { it in plan.items.indices }
                    if (!valid) {
                        audit(ApprovalAudit.SCOPE_CARD, ApprovalAudit.RESULT_REJECTED, ctx.risk, ctx.outward, flowOf(sessionId).value.preset.id)
                        "rejected"
                    } else {
                        // The engine's whole batch is refused; only the checked rows run as one
                        // deterministic app-initiated call whose consent digest covers exactly those rows.
                        audit(ApprovalAudit.SCOPE_CARD, ApprovalAudit.RESULT_REJECTED, ctx.risk, ctx.outward, flowOf(sessionId).value.preset.id)
                        val display = plan.display(outcome.selected)
                        val dispatchedDigest = FileMovePlan.argsDigest(narrowed)
                        val planCallId = "plan-${UUID.randomUUID()}"
                        appendLocal(sessionId, ApprovalAudit.TYPE, ApprovalAudit.record(
                            tool = tool,
                            scope = ApprovalAudit.SCOPE_CARD,
                            result = ApprovalAudit.RESULT_ALLOWED_ONCE,
                            preset = flowOf(sessionId).value.preset.id,
                            risk = ctx.risk?.name,
                            outward = ctx.outward,
                            callId = planCallId,
                            source = ApprovalAudit.SOURCE_APP,
                            argsDigest = dispatchedDigest,
                            displayedIntentDigest = ApprovalIntent.binding(display, dispatchedDigest, System.currentTimeMillis()).displayedIntentDigest,
                            bindingMethod = ApprovalIntent.ConsentBinding.METHOD,
                        ), forcePersist = true)
                        capabilities.invoke(buildJsonObject {
                            put("tool", tool)
                            put("sessionId", sessionId)
                            put("callId", planCallId)
                            put("args", narrowed)
                            put("argsDigest", dispatchedDigest)
                        }, viaEngine = false)
                        appendLocal(sessionId, "app/notice", buildJsonObject {
                            put("kind", PLAN_EXECUTED)
                            put("text", context.getString(R.string.plan_executed_n, outcome.selected.size, plan.items.size))
                            put("note", "$tool: executed ${outcome.selected.size}/${plan.items.size} checked rows")
                        })
                        "rejected"
                    }
                }
            }
        }

        when (arrival) {
            is ApprovalUnitTable.Arrival.Leader -> {
                // A non-outward, non-dangerous approval can be answered from the notification's two
                // buttons when the notification's semantic preview is complete, confident and
                // preflight-verifiable: the approver sees what will happen without opening an
                // activity that occludes the screen they were using. Dangerous, outward, unverified
                // or truncated calls keep the full card.
                try {
                    val canAlways = ctx.canDelegate
                    val shownScope = if (canAlways) ctx.scope else null
                    val outcome = awaitCard(sessionId, PendingApproval(key, sessionId, tool, callId, p.s("reason"), args, ctx.risk, canAlways, shownScope,
                        intentScopes = if (intentBundle.size > 1) intentBundle else emptyList(),
                        untrusted = ctx.untrusted, outward = ctx.outward, unrestricted = ctx.unrestricted,
                        intent = ctx.intent, preflightVerifiable = descriptor?.preflightVerifiable ?: false,
                        finalitySink = ctx.finalitySink, ruleId = ruleId?.toString(),
                        canRatify = ratifyCandidates.containsKey(key),
                        crossAppRatified = ApprovedCalls.crossApp(settings.current().approvedCalls, ctx, foreground),
                        hint = denialHint,
                        contentSource = ctx.contentSource,
                        untrustedSources = live.untrustedSources,
                        untrustedSummaries = live.untrustedSummaries,
                        target = ctx.target?.takeIf { it.level != ScreenTargetPolicy.Level.UNKNOWN },
                        screenTrustKey = screenTrustKey,
                        canTrustScreenTarget = screenTrustKey != null,
                    ), key, approvals, deferred) {
                        if (cardUnseen(sessionId)) {
                            val preview = ApprovalIntent.notificationPreview(ctx.intent, tool)
                            val quickAnswer = if (ctx.quickAnswerEligible(preview.truncated)) key else null
                            if (quickAnswer != null) quickAnswerBindings[key] = QuickAnswerBinding(foreground, System.currentTimeMillis())
                            announceWaiting(
                                sessionId, context.getString(R.string.notif_approval_title),
                                context.getString(R.string.notif_approval_text,
                                    preview.text), requestKey = quickAnswer)
                        }
                    }
                    // Publish the single decision to every follower; each completes its own deferred.
                    approvalUnits.decide(key, outcome).forEach { (fk, fo) -> approvals[fk]?.complete(fo) }
                    return settle(outcome)
                } finally {
                    // Leader gone before deciding (cancel / engine loss): reject every follower, no hang.
                    approvalUnits.depart(key).forEach { (rk, ro) -> approvals[rk]?.complete(ro) }
                    approvals.remove(key)
                    clearRatify(key)
                    quickAnswerBindings.remove(key)
                }
            }
            is ApprovalUnitTable.Arrival.Follower -> {
                // No new card, no FIFO slot: wait for the leader's broadcast on this request's own deferred.
                try {
                    return settle(deferred.await())
                } finally {
                    approvalUnits.depart(key)
                    approvals.remove(key)
                    clearRatify(key)
                }
            }
            is ApprovalUnitTable.Arrival.Decided -> {
                // The unit was already decided while this request registered; no second card.
                deferred.complete(arrival.outcome)
                approvalUnits.depart(key)
                approvals.remove(key)
                clearRatify(key)
                return settle(arrival.outcome)
            }
        }
    }

    /**
     * P0′-SEC T0-3: a tool that moves data off the device or to another app/user. Full and Ask
     * presets confirm these before acting; a plain "2 messaging tools" list left share/clipboard/
     * browser-submit/shared-storage writes silently open in the default (Full) preset.
     */
    private fun isOutward(sessionId: String, tool: String, args: String?): Boolean {
        if (OutwardClassification.isOutward(tool, args)) return true
        // Writes into shared storage are readable by other apps: data leaving the app's own sandbox.
        // Resolve each tool's real target paths (relative paths included) and classify them;
        // a mixed call with any shared-storage target is outward even if another target is private.
        // The folder the user picked in the system SAF picker is the consent boundary: a write inside
        // an active granted root is not an unasked egress (FileTools refuses anything outside them).
        if (tool in SHARED_STORAGE_WRITE_TOOLS) {
            return io.github.jackwener.dsh.core.capability.tools.SharedStorageEgress.isOutward(
                tool, args, Environment.getExternalStorageDirectory().path,
                safRootsStore.get().registry.visible(System.currentTimeMillis(), sessionId).map { it.path },
            )
        }
        return false
    }

    /**
     * Tool-level guard for a sibling in a task-scoped bundle: the same criteria that make a call
     * delegable, minus the per-call checks (unknown arguments, once-only call shapes) that only a
     * concrete call can answer. Anything a card may not grant for a whole task stays out.
     */
    private fun canBundleTool(tool: String): Boolean {
        val d = capabilities.descriptor(tool) ?: return false
        return ApprovalPolicy.grantableTool(tool, d.risk, d.finalitySink, d.preflightVerifiable)
    }

    /**
     * Shows [card] in [owner]'s composer slot (queued behind earlier cards of its kind) until
     * [deferred] is answered, or the request is cancelled because its engine generation ended. The
     * card always leaves the slot, even when the waiting coroutine is cancelled.
     */
    private suspend fun <T> awaitCard(owner: String, card: Any, key: String, registry: MutableMap<String, CompletableDeferred<T>>,
                                      deferred: CompletableDeferred<T>, announce: suspend () -> Unit): T {
        val arrivedAt = System.currentTimeMillis()
        try {
            io.github.jackwener.dsh.core.platform.DshUi.awaitInputBoundary(arrivedAt) { deferred.isActive }
            mutate(owner) { it.withPending(card) }
            // Settle burst before alerting: a run that queues several calls behind one user action
            // must not fire a stack of notifications, and a composer that just took focus is never
            // interrupted by an alert for a card that is already answered inline.
            delay(800)
            // Only active typing suppresses the alert: an unsent draft left unfocused must never
            // silently swallow a pending approval's notification.
            if (deferred.isActive && !io.github.jackwener.dsh.core.platform.DshUi.isInputActive()) announce()
            return deferred.await()
        } finally {
            registry.remove(key)
            withContext(NonCancellable) {
                mutate(owner) { it.withoutPending(key) }
                // The card is gone, so its notification must go too — whichever way it was answered
                // (the in-app card, the notification's quick-answer buttons, a cancel, or a timeout).
                // The notification is posted with the conversation as its tag and ID_SESSION as its
                // slot, so cancelling that pair clears it; a quick answer from the notification
                // otherwise leaves a tappable card that can no longer do anything.
                Notifications.cancelSession(context, owner, Notifications.ID_SESSION)
            }
        }
    }

    /** The skill this turn loaded, if any: display-only provenance for a rule the turn writes. */
    suspend fun recentSkill(sessionId: String): String? = SkillProvenance.recent(flowOf(sessionId).value.events)

    private suspend fun callArguments(root: String, own: String?, callId: String?): String? {
        callId ?: return null
        for (id in listOfNotNull(own, root).distinct()) {
            flowOf(id).value.events.lastOrNull { it.type == "tool/call" && it.data.s("callId") == callId }?.let { return it.data.s("arguments") }
        }
        return null
    }

    /** [fromNotification] enables the quick-answer foreground/TTL binding; in-app cards are unbound. */
    fun answerApproval(requestKey: String, outcome: ApprovalOutcome, fromNotification: Boolean = false) {
        if (fromNotification) {
            val binding = quickAnswerBindings[requestKey]
            val valid = binding != null &&
                System.currentTimeMillis() - binding.issuedAt <= QUICK_ANSWER_TTL_MS &&
                binding.foreground == foregroundOf()
            if (!valid) {
                quickAnswerBindings.remove(requestKey)
                approvals[requestKey]?.complete(ApprovalOutcome.Reject)
                return
            }
        }
        val candidate = ratifyCandidates.remove(requestKey)
        val pending = ratifyPending.remove(requestKey)
        if (outcome == ApprovalOutcome.Reject || outcome is ApprovalOutcome.RejectReason) {
            scope.launch {
                runCatching {
                    if (pending != null) {
                        val now = System.currentTimeMillis()
                        settings.setApprovedCalls(
                            ApprovedCalls.recordDeny(settings.current().approvedCalls, pending.ctx, pending.foreground, now))
                        MemoryLogic.denialEpisode(pending.ctx.tool, pending.foreground, pending.reason, now)
                            ?.let { memory.rememberEpisode(it) }
                    }
                }
            }
        }
        if (outcome == ApprovalOutcome.RatifyAndAllowOnce) {
            if (candidate == null) {
                approvals[requestKey]?.complete(ApprovalOutcome.Reject)
                return
            }
            scope.launch {
                runCatching {
                    if (settings.current().experienceEnabled)
                        settings.setApprovedCalls(ApprovedCalls.recordAllow(settings.current().approvedCalls, candidate, System.currentTimeMillis()))
                }
                approvals[requestKey]?.complete(ApprovalOutcome.AllowOnce)
            }
        } else {
            approvals[requestKey]?.complete(outcome)
        }
    }

    /** Revoke one ratified call; the next identical call asks again. */
    fun revokeApprovedCall(call: ApprovedCall) = scope.launch {
        settings.setApprovedCalls(settings.current().approvedCalls.filterNot { it == call })
    }

    /**
     * execution-point check of the approval binding for a device-tool call. Returns an error
     * string when the call differs from what the user approved (tool name, arguments digest, or an
     * engine run that has since ended); null means allowed — either the binding matched (consumed)
     * or there is none (a direct rule step, which has no approval chain: 未覆盖，照常放行).
     */
    fun verifyApproval(
        sessionId: String, callId: String, tool: String, digest: String?, requireBinding: Boolean,
        localDigest: String? = null,
    ): String? {
        val gen = engineOf(states[sessionId]?.value?.hostId).generation
        return bindings.verify(
            sessionId, callId, tool, digest, gen, System.currentTimeMillis(), requireBinding, localDigest,
        )
    }

    private suspend fun ask(p: JsonObject): JsonElement {
        val sessionId = p.s("sessionId") ?: throw JsonRpcException(-32602, "no session")
        // A subagent's own id has no rule prefix; the conversation it belongs to (its root) decides.
        val owner = rootOf(sessionId)
        if (ruleIdOfSession(owner) != null) throw JsonRpcException(-32000, "PROVIDER_ERROR: unattended session cannot ask the user")
        val key = p.s("requestId") ?: UUID.randomUUID().toString()
        val qs = p.a("questions")?.mapNotNull { el ->
            val o = el as? JsonObject ?: return@mapNotNull null
            PendingQuestion.Question(
                id = o.s("id") ?: return@mapNotNull null,
                header = o.s("header"),
                text = o.s("question") ?: o.s("text") ?: "",
                detail = o.s("detail"),
                options = o.a("options")?.mapNotNull { opt ->
                    when (opt) {
                        is JsonObject -> opt.s("label")?.let { PendingQuestion.Option(it, opt.s("description")) }
                        is JsonPrimitive -> PendingQuestion.Option(opt.content, null)
                        else -> null
                    }
                } ?: emptyList(),
                multi = o.b("multiSelect") == true,
            )
        } ?: emptyList()
        val deferred = CompletableDeferred<JsonElement>()
        questions[key] = deferred
        return awaitCard(owner, PendingQuestion(key, owner, qs), key, questions, deferred) {
            if (cardUnseen(owner)) announceWaiting(owner, context.getString(R.string.notif_question_title), qs.firstOrNull()?.text)
        }
    }

    private suspend fun rootOf(sessionId: String): String {
        var id = sessionId
        repeat(8) { id = dao.get(id)?.parentId ?: return id }
        return id
    }

    /** Called when the runtime cancels a pending question (`user-question.cancelled`). */
    fun cancelQuestion(requestKey: String) { questions[requestKey]?.completeExceptionally(JsonRpcException(-32000, "cancelled")) }

    /** answers: questionId -> selected labels plus an optional custom text. */
    fun answerQuestion(requestKey: String, answers: Map<String, Pair<List<String>, String?>>) {
        questions[requestKey]?.complete(buildJsonObject {
            putJsonArray("answers") {
                answers.forEach { (id, a) -> addJsonObject {
                    put("id", id)
                    put("selected", buildJsonArray { a.first.forEach { add(it) } })
                    a.second?.takeIf { it.isNotBlank() }?.let { put("custom", it) }
                } }
            }
        })
    }

    /**
     * A device tool needs an Android permission that is not granted. Shows the permission card in
     * the composer slot and suspends until the user grants (true, the call is retried) or declines.
     */
    suspend fun requestPermission(sessionId: String, toolName: String, what: String): Boolean {
        val owner = rootOf(sessionId)
        val key = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<Boolean>()
        permissions[key] = deferred
        return awaitCard(owner, PendingPermission(key, owner, toolName, permissionIdFor(what), what), key, permissions, deferred) {
            if (cardUnseen(owner)) announceWaiting(owner, context.getString(R.string.perm_card_strip), what)
        }
    }

    fun answerPermission(requestKey: String, granted: Boolean) { permissions[requestKey]?.complete(granted) }

    /** 请求目标本身是否为平台不可授予的受保护根（区分于「找不到可授权父目录」）。 */
    fun protectedStorageRoot(path: String): Boolean = safRootsStore.get().registry.platformUngrantable(path)

    /** 目标路径最近存在且平台允许授予的目录；null = 无法经 SAF 授权，不弹无效卡片。 */
    fun grantableStoragePath(path: String): String? =
        safRootsStore.get().registry.grantableParent(path) { runCatching { java.io.File(it).isDirectory }.getOrDefault(false) }

    /** 当前会话可见的已授权存储根路径（Global + 本会话），用于告知模型可访问范围。 */
    fun visibleStorageRoots(sessionId: String): List<String> =
        safRootsStore.get().registry.visible(System.currentTimeMillis(), sessionId).map { it.path }

    /**
     * 工具命中 `saf_not_granted` 时的 JIT 授权卡：[wanted] 已由 [grantableStoragePath]
     * 解析为真实存在且可授予的目录；[wanted] 为 null 时允许用户在系统选择器中自选任意合法目录
     * （不依赖模型猜测路径）。挂起当前调用直到用户选 本轮/本会话/全局或拒绝（null）。
     */
    suspend fun requestStorageGrant(sessionId: String, toolName: String, wanted: String?): io.github.jackwener.dsh.core.capability.tools.SafScope? {
        if (sessionId.isEmpty()) return null
        val owner = rootOf(sessionId)
        val key = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<io.github.jackwener.dsh.core.capability.tools.SafScope?>()
        storageGrants[key] = deferred
        storageGrantCtx[key] = owner to wanted
        return try {
            val what = wanted ?: context.getString(R.string.saf_grant_any)
            awaitCard(owner, PendingPermission(key, owner, toolName, null, what, safPath = wanted ?: ""), key, storageGrants, deferred) {
                if (cardUnseen(owner)) announceWaiting(owner, context.getString(R.string.perm_card_strip), what)
            }
        } finally {
            storageGrantCtx.remove(key)
        }
    }

    /**
     * 用户点了某一档：系统目录选择器返回 [uri] 后，先按 [scope] 登记根，再兑现 deferred。
     * 顺序关键——工具调用重试前根必须已经生效，否则会二次命中 saf_not_granted。
     * 取消（scope == null 或 uri == null）按拒绝处理；选中的目录不覆盖 [wanted] 时保留卡片重选。
     * 返回 false 仅表示“选中目录不覆盖目标”，用于卡片提示，不代表授权失败。
     */
    fun answerStorageGrant(requestKey: String, scope: io.github.jackwener.dsh.core.capability.tools.SafScope?, uri: android.net.Uri?): Boolean {
        val ctx = storageGrantCtx[requestKey] ?: return true
        if (scope == null || uri == null) {
            storageGrants.remove(requestKey)?.complete(null)
            return true
        }
        val source = if (scope == io.github.jackwener.dsh.core.capability.tools.SafScope.Global)
            io.github.jackwener.dsh.core.capability.tools.SafSource.User
        else io.github.jackwener.dsh.core.capability.tools.SafSource.Request
        val target = ctx.second?.takeIf { it.isNotBlank() }
        val root = if (target == null) {
            safRootsStore.get().grantAny(uri, source, "just-in-time storage grant", scope, ctx.first)
        } else {
            safRootsStore.get().grantForTarget(
                uri, target,
                pathOf = { u -> Workspace.pickedDir(context, u)?.dir?.path },
                source = source,
                reason = "just-in-time storage grant",
                scope = scope,
                sessionId = ctx.first,
            )
        } ?: return false
        // 用户已通过目录选择器明确同意该文件夹；同一文件夹内的写入视为同一意图，
        // 登记会话范围授权，避免引擎侧再弹一次通用审批卡（outward 仍如实记账）。
        if (scope != io.github.jackwener.dsh.core.capability.tools.SafScope.Turn) {
            ScopeKey.writeScopes(root.path, externalRoot).forEach { sessionGrants.grant(ctx.first, it) }
            _grantsRevision.update { it + 1 }
        }
        storageGrants.remove(requestKey)?.complete(scope)
        return true
    }

    /**
     * A step only the user can do (hand_to_user, a protected page): the 我来处理 / 跳过 card. On 我来处理
     * [handOver] puts the app on the user's screen (false: it already is there) and the card turns into
     * 处理好了 / 我自己做完了 / 不做了. Returns the final answer; [TakeoverAnswer.Abort] also when the
     * request is cancelled with its engine generation.
     */
    suspend fun requestTakeover(sessionId: String, toolName: String, reason: String, kind: String, handOver: suspend () -> Boolean): TakeoverAnswer {
        val owner = rootOf(sessionId)
        val key = UUID.randomUUID().toString()
        var card = PendingTakeover(key, owner, toolName, reason, kind)
        var deferred = CompletableDeferred<TakeoverAnswer>().also { takeovers[key] = it }
        val arrivedAt = System.currentTimeMillis()
        try {
            io.github.jackwener.dsh.core.platform.DshUi.awaitInputBoundary(arrivedAt) { deferred.isActive }
            if (!deferred.isActive) return TakeoverAnswer.Abort
            mutate(owner) { it.withPending(card) }
            announceWaiting(owner, context.getString(R.string.takeover_title), reason, Notifications.ID_SESSION_TAKEOVER)
            val first = deferred.await()
            if (first != TakeoverAnswer.Start) return first
            // Taps while the app moves still reach the first, answered card and are dropped.
            val moved = handOver()
            deferred = CompletableDeferred<TakeoverAnswer>().also { takeovers[key] = it }
            card = card.copy(stage = PendingTakeover.Stage.HandedOver, moved = moved)
            mutate(owner) { it.withTakeover(card) }
            return deferred.await()
        } finally {
            takeovers.remove(key)
            withContext(NonCancellable) {
                runCatching { Notifications.cancelSession(context, owner, Notifications.ID_SESSION_TAKEOVER) }
                mutate(owner) { it.withoutPending(key) }
            }
        }
    }

    fun answerTakeover(requestKey: String, answer: TakeoverAnswer) { takeovers[requestKey]?.complete(answer) }

    /**
     * A card of [sessionId]'s conversation waits for the user: its notification in slot [id] (SessionNotices:
     * only for the user's own sessions, muted or not). Also the unlock wait of a device call (CapabilityHub).
     *
     * [requestKey] non-null adds the notification's quick-answer buttons (see NotificationApproval);
     * only the approval path passes one, and only when that gate allows it.
     */
    suspend fun announceWaiting(sessionId: String, headline: String, detail: String?, id: Int = Notifications.ID_SESSION,
                                requestKey: String? = null) {
        val owner = rootOf(sessionId)
        SessionNotices.waiting(context, owner, dao.get(owner), flowOf(owner).value.title, headline, detail, id, requestKey)
    }

    /** The wait announced in slot [id] is over. */
    suspend fun clearWaiting(sessionId: String, id: Int) = Notifications.cancelSession(context, rootOf(sessionId), id)

    /** Engine refused a step because a token/cost budget is exhausted. */
    suspend fun onBudgetExceeded(p: JsonObject) {
        val sessionId = p.s("sessionId") ?: return
        appendLocal(rootOf(sessionId), "app/notice", buildJsonObject {
            put("text", context.getString(R.string.budget_exceeded, p.s("kind") ?: "", p.s("used") ?: "", p.s("limit") ?: ""))
        })
    }

    /** A device call of [sessionId] waits for the phone to be unlocked. Ignored for a session that is no longer running. */
    suspend fun setWaitingForUnlock(sessionId: String, waiting: Boolean) = withContext(NonCancellable) {
        mutate(rootOf(sessionId)) { if (waiting && !it.running) it else it.copy(waitingForUnlock = waiting) }
    }

    private suspend fun onTurnFinished(sessionId: String) {
        // Turn 根仅本轮有效：turn 结束即清理，expiresAt 只是时间兜底。
        safRootsStore.get().revokeSession(sessionId, setOf(io.github.jackwener.dsh.core.capability.tools.SafScope.Turn))
        // 本任务内授权同理：回合结束即整组失效，TTL 只是兜底（与 Turn 根同一语义）。
        if (intentGrants.revokeSession(sessionId) > 0) _grantsRevision.update { it + 1 }
        if (waitForNetwork(sessionId)) return
        val live = flowOf(sessionId).value
        // 被本轮取消收尾的会话（stop/hold）：队列消息交回输入框（settleTurn 已清队列），不再自动发出。
        if (live.queue.isNotEmpty() && sessionId !in stoppingTurns) {
            val next = live.queue.first()
            mutate(sessionId) { it.copy(queue = it.queue.drop(1)) }
            scope.launch { prompt(sessionId, next.text) }
            return
        }
        if (!hasRunning(live.hostId)) engineOf(live.hostId).scheduleIdleShutdown()
        // P1-1 "会话结束即关": when no local session is running any more, close the shared adbd port —
        // but only if no real adb command is in flight/grace (a session that merely talks cannot pin it).
        // Remote conversations (hostId != null) never touch this phone's adbd.
        if (live.hostId == null && !hasRunning(null)) {
            val adb = localAdb.get()
            if (adb.shouldCloseOnSessionEnd()) adb.closeOnSessionEnd()
        }
        // Only the user's own conversations (#43): a plugin's background session has no row, a subagent has a parent.
        val row = dao.get(sessionId) ?: return
        if (!SessionVisibility.userFacing(sessionId, row)) return
        if (!isViewed(sessionId) || !AppVisibility.isForeground) dao.setUnread(sessionId, true)
        if (!AppVisibility.isForeground) {
            val last = Projector.conversation(live.events, running = false).turns.lastOrNull()
            SessionNotices.turnFinished(context, sessionId, row, live.title, last)
        }
    }

    /**
     * The turn just ended failed with a network-type model error ([NETWORK_CODES], already retried
     * for ~25 s by dsh's llm-retry) while the phone has no validated internet, e.g. the agent itself
     * turned Wi‑Fi off. Instead of a final failure the session stays running, waiting (no wake lock)
     * for the network, and then gets one continuation prompt. One automatic continuation per turn
     * (shared with [onEngineLost], see [autoContinued]): the continuation turn failing offline again
     * is a final failure. Stop or a new prompt ends the wait. Returns whether it waits.
     */
    private suspend fun waitForNetwork(sessionId: String): Boolean {
        val flow = flowOf(sessionId)
        val end = flow.value.events.lastOrNull { it.type == "turn/start" || it.type == "turn/end" }?.takeIf { it.type == "turn/end" } ?: return false
        val reason = end.data.o("reason")
        if (reason?.s("kind") != "error" || reason.o("error")?.s("code") !in NETWORK_CODES) return false
        // A computer's dsh (#51) has its own network: the phone being offline says nothing about its errors.
        if (flow.value.hostId != null) return false
        if (dao.get(sessionId)?.parentId != null || Connectivity.online(context) || !autoContinued.add(sessionId)) return false
        android.util.Log.w(TAG, "session $sessionId: turn failed offline; continuing when the network is back")
        // Marked running like a live turn, so an app restart meanwhile shows it as interrupted (继续).
        dao.setRunning(sessionId, true)
        mutate(sessionId) { it.copy(running = true, waitingForNetwork = true, runStartedAt = System.currentTimeMillis()) }
        appendLocal(sessionId, "app/notice", buildJsonObject { put("kind", NETWORK_WAIT); put("text", context.getString(R.string.network_wait)) })
        scope.launch {
            combine(Connectivity.onlineFlow(context), flow) { online, s -> online || !s.waitingForNetwork }.first { it }
            if (!flow.value.waitingForNetwork) return@launch
            mutate(sessionId) { it.copy(waitingForNetwork = false) }
            prompt(sessionId, CONTINUE_AFTER_NETWORK, ruleIdOfSession(sessionId), fromApp = true)
        }
        return true
    }

    /**
     * The engine channel closed unexpectedly (AC8). dsh's `session/resume` only repairs the
     * interrupted final turn (closes dangling tool calls) and cannot continue it, so recovery is:
     * after the [RestartPolicy][io.github.jackwener.dsh.core.engine.RestartPolicy] backoff
     * ([retryInMs]) each interrupted root session is resumed (prompt() does that once per engine
     * generation) and sent one continuation prompt that tells the model what happened. A session
     * gets one automatic continuation per turn; a second loss in the same turn, or an open circuit
     * breaker ([retryInMs] == null), leaves the visible engine_lost error with its 继续 button.
     */
    suspend fun onEngineLost(gen: Int, retryInMs: Long?, source: SdkEngine = engine) {
        if (runtimeKey(source) in stoppingRuntimes) return
        val hostId = source.hostId
        val remote = hostId != null
        android.util.Log.w(TAG, "${if (remote) "remote $hostId" else "engine"} gen $gen lost; retry in $retryInMs ms")
        cancelPending(hostId)
        // A session waiting for the network has no turn in the engine; its continuation starts a new one.
        val waiting = states.values.map { it.value }.filter { it.waitingForNetwork }.map { it.sessionId }.toSet()
        // Only the lost runtime's conversations (#51).
        val running = states.values.map { it.value }.filter { it.running && it.hostId == hostId }.map { it.sessionId }.toSet() +
            dao.running().filter { it.hostId == hostId }.map { it.id } - waiting
        val roots = mutableListOf<String>()
        running.forEach { id ->
            dao.setRunning(id, false)
            if (dao.get(id)?.parentId == null) roots += id
            else mutate(id) { it.idle() }
        }
        val resume = mutableListOf<String>()
        roots.forEach { id ->
            if (retryInMs != null && autoContinued.add(id)) {
                resume += id
                // Continues the same task: its queue stays and is sent after the continuation, as usual;
                // steers the lost engine never ran join it (the resumed engine drops them).
                mutate(id) { it.steersQueued().copy(running = true, startingEngine = true, runStartedAt = System.currentTimeMillis(), waitingForUnlock = false) }
                appendLocal(id, "app/notice", buildJsonObject {
                    put("kind", ENGINE_RECOVERING); put("text", context.getString(if (remote) R.string.remote_recovering else R.string.engine_recovering))
                })
            } else {
                mutate(id) { it.idle() }
                appendLocal(id, "app/error", buildJsonObject {
                    if (remote) {
                        put("kind", RemoteErrors.KIND); put("code", RemoteException.Kind.Disconnected.name)
                        put("message", context.getString(R.string.err_remote_lost))
                    } else {
                        put("kind", "engine_lost")
                        put("message", context.getString(if (retryInMs == null) R.string.err_engine_crash_loop else R.string.err_engine_lost))
                    }
                })
            }
        }
        if (resume.isEmpty() || retryInMs == null) return
        scope.launch {
            delay(retryInMs)
            // Skip sessions the user stopped during the backoff.
            resume.filter { flowOf(it).value.running }.forEach { id -> scope.launch { prompt(id, if (remote) CONTINUE_AFTER_DISCONNECT else CONTINUE_AFTER_CRASH, ruleIdOfSession(id), fromApp = true) } }
        }
    }

    private suspend fun recordUsage(data: JsonObject) {
        val u = Usage.of(data.o("usage")) ?: return
        val day = LocalDate.now().toString()
        val cur = usage.get(day) ?: UsageEntity(day, 0, 0, 0)
        // inputTokens is the whole prompt (cached part included), cachedTokens the cache hits within it.
        usage.upsert(cur.copy(inputTokens = cur.inputTokens + u.input, outputTokens = cur.outputTokens + u.output, cachedTokens = cur.cachedTokens + u.cacheRead))
    }

    private companion object {
        const val TAG = "SessionStore"
        const val RESUME_RETRY_MS = 1_000L
        const val QUICK_ANSWER_TTL_MS = 10 * 60_000L
        /** P0′-SEC T0-5: the engine never accepted the conversation's permission preset; the turn was aborted fail-closed. */
        const val PERMISSION_SYNC_ERROR = "permission_sync"
        /**
         * P0′-SEC T0-3: tools that move data off-device or to another app/user. Full/Ask presets
         * confirm these. Beyond point-to-point messaging this now covers cross-app sharing,
         * clipboard writes, notifications that launch arbitrary PendingIntents, browser form
         * submission, and shell commands that can upload local files.
         */
        /** Tools whose writes can land in shared storage (other apps can read): classify by arguments. */
        val SHARED_STORAGE_WRITE_TOOLS = ScopeKey.WRITE_TOOLS
        /** Model-facing continuation after an engine crash (the interrupted tool calls were closed by session/resume). */
        const val CONTINUE_AFTER_CRASH = APP_PROMPT_PREFIX + "The agent engine stopped unexpectedly and was restarted, so your previous turn was " +
            "interrupted. Every tool call above that has a successful result already took effect: do NOT call any tool to repeat or " +
            "re-apply it, even if the device state now looks different (the user may have changed it since). A call without a result " +
            "may not have run; check before redoing only that one. Then continue the remaining steps; if nothing is left, just give the final reply."

        /** Model-facing continuation after the link to a computer's dsh dropped (#51; that dsh ended with it, session/resume closed the calls). */
        const val CONTINUE_AFTER_DISCONNECT = APP_PROMPT_PREFIX + "The connection between the user's phone and this computer dropped, which " +
            "ended the agent process, so your previous turn was interrupted. Every tool call above that has a successful result already " +
            "took effect: do NOT repeat or re-apply it. A call without a result may not have run; check before redoing only that one. Then " +
            "continue the remaining steps; if nothing is left, just give the final reply."

        /** Model-facing continuation once the phone is back online after a turn failed offline ([waitForNetwork]). */
        const val CONTINUE_AFTER_NETWORK = APP_PROMPT_PREFIX + "The network dropped and your previous reply could not be sent, so your " +
            "previous turn ended early; the network is back now. Every tool call shown above already ran and its effect is done. Do NOT call " +
            "any tool to repeat or re-apply them, even if the device state now looks different: the user may have changed it since " +
            "(e.g. turned the network back on). Only do steps of the task that were never attempted; if all its actions are done, just give the final reply."

        /** Model-facing prompt of 继续 on an end card ([continueTask]). */
        const val CONTINUE_TASK = APP_PROMPT_PREFIX + "The user tapped Continue: carry on with the task from where it stopped. First check the todo " +
            "list and the tool results above: every action with a successful result already took effect, so do NOT repeat it. Then do the " +
            "remaining items, keeping the todo list current, until the task is done; if you have to stop, say why, what is done and what remains."

        /** Model error codes of a request that could not reach the provider (dsh LlmError). */
        val NETWORK_CODES = setOf("TRANSPORT", "TIMEOUT")

        /** App-local record of a user rename (#89). */
        const val USER_TITLE = "app/title"
        /** Durable events that replace the transient live preview. */
        val LIVE_DRAFT_CLEARS = setOf("assistant/message", "assistant/attempt", "turn/end", "app/stopped", "app/error")
        /** Log-only records the phone UI never shows; they carry the whole prompt and tool schema. */
        val UNLOGGED = setOf("request/header", "request/context", "system/message", "developer/message", "session/end-seed",
            // The title call's request (#89): it repeats the first message and reply.
            "session/title-llm-request",
            // A web search's DeepSeek Messages request; the web_search call and result show it.
            "web/deepseek-search-llm-request",
            // plugin-mode's selection record and dsh's model selection (android/session/model); the session row holds both.
            "plugin:android-mode/selected", "model/selection")

        /** Maps a PermissionMissingException description to a PermissionCatalog id. */
        fun permissionIdFor(what: String): String? {
            val w = what.lowercase()
            return when {
                "accessibility" in w -> "accessibility"
                "notification access" in w -> "notif_access"
                "do not disturb" in w -> "dnd"
                "modify system" in w -> "write_settings"
                "shizuku" in w -> null
                "termux" in w -> "termux"
                listOf("contacts", "sms", "call log", "calendar").any { it in w } -> "comms"
                "location" in w -> "location"
                "bluetooth" in w -> "bluetooth"
                else -> null
            }
        }
    }
}
