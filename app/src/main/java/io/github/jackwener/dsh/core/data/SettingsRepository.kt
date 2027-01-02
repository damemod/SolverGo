package io.github.jackwener.dsh.core.data

import io.github.jackwener.dsh.core.engine.EngineRuntimeEnv
import io.github.jackwener.dsh.core.capability.ScreenPrivacy
import android.content.Context
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import io.github.jackwener.dsh.core.designsystem.CustomThemePack
import io.github.jackwener.dsh.core.designsystem.ThemePacks
import io.github.jackwener.dsh.core.extensions.McpServer
import io.github.jackwener.dsh.core.extensions.RegistryMode
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.model.SessionMode
import io.github.jackwener.dsh.core.model.SessionModes
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.provider.EngineCatalog
import io.github.jackwener.dsh.core.provider.ModelChoice
import io.github.jackwener.dsh.core.provider.ModelPrice
import io.github.jackwener.dsh.core.provider.ModelReasoning
import io.github.jackwener.dsh.core.provider.ReasoningLevels
import io.github.jackwener.dsh.core.provider.ProviderConfig
import io.github.jackwener.dsh.core.provider.resolveChoice
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import javax.inject.Inject
import javax.inject.Singleton

private val Context.store by preferencesDataStore("settings")

enum class ThemeMode { System, Light, Dark }

/** Floating ball and its status capsule size (#117): the ball keeps a 48dp touch window and 8dp edge margin. */
enum class BallSize(val ballDp: Int, val textSp: Float) { Small(40, 12f), Medium(48, 13f), Large(60, 16f) }
/** Idle floating-ball opacity; active states always render fully opaque. */
enum class BallOpacity(val alpha: Float) { Light(0.45f), Medium(0.7f), Solid(0.9f) }

/** Whether the app may skip the first-run credential onboarding. Pure, unit-testable — no Android dependency.
 *  A skip is not a credential: [hasCredential] or an enabled provider is the real gate; [skipped] only
 *  suppresses the guide page so a returning user lands on home directly. */
internal fun pastOnboarding(hasCredential: Boolean, hasEnabledProvider: Boolean, skipped: Boolean): Boolean =
    hasCredential || hasEnabledProvider || skipped

/** dsh "工作步骤展示": how much process detail completed turns keep open. */
enum class WorkDetails { Compact, Standard, Detailed }

/** dsh "繁忙时的发送行为". */
enum class BusySend { Steer, Queue, StopThenSend }

/**
 * Reasoning effort ids accepted by the DeepSeek adapter (`packages/llm/llm-deepseek/src/model-info.ts`).
 * DeepSeek only; third-party models offer the levels the engine reports for them (ModelReasoning.kt).
 */
enum class Effort(val id: String, val label: String) {
    Off("off", "Off"), Low("low", "Low"), High("high", "High"), Max("max", "Max");
    companion object { fun of(id: String?) = entries.firstOrNull { it.id == id } ?: High }
}

data class Settings(
    /** Selected route: "" = DeepSeek (key or account), else a third-party provider's route id ([providers]). */
    val provider: String = "",
    val model: String = DEFAULT_MODEL,
    val effort: Effort = Effort.High,
    /** Device tool groups the user switched off (everything else is offered to the agent). */
    val disabledGroups: Set<ToolGroup> = emptySet(),
    /** Apps whose notifications DSH must not read (default: none — every app is readable). */
    val notificationBlocked: Set<String> = emptySet(),
    /** D-1: packages whose screen the screen tools must not read/capture/operate (default: none). */
    val screenBlocked: Set<String> = emptySet(),
    /** D-1: user-editable local regexes redacted from model-facing screen text and screenshots. */
    val screenRedactionPatterns: List<String> = emptyList(),
    /** D-1 per-app redaction rules; applied on top of the global [screenRedactionPatterns]. */
    val screenRedactionByApp: Map<String, List<String>> = emptyMap(),
    /** SAF 白名单根（系统 tree URI + 映射后的规范路径）；空 = 未向任何共享存储目录授权。 */
    val safRoots: List<io.github.jackwener.dsh.core.capability.tools.SafRoot> = emptyList(),
    val floatingBall: Boolean = false,
    /** 操作时显示状态: the ball's status capsule, and the border while the agent operates the user's screen. */
    val ballStatus: Boolean = true,
    val ballMini: Boolean = true,
    val ballSize: BallSize = BallSize.Medium,
    val ballOpacity: BallOpacity = BallOpacity.Medium,
    /** B07 主动建议（只读陪伴）: off by default; needs the floating ball and accessibility to show anything. */
    val proactiveEnabled: Boolean = false,
    /** B07: apps the user silenced for companion mode (`companion|<package>`); the settings page can restore them. */
    val proactiveNever: Set<String> = emptySet(),
    /** B07: local counters + pacing budget (`ProactivePolicy.encode`), never screen text. */
    val proactiveStats: String = "",
    val dailyTokenLimit: Long = 0,
    val sessionTokenLimit: Long = 0,
    val theme: ThemeMode = ThemeMode.System,
    /** Selected theme pack id (built-in "minimal"/"classic" or a custom id). Unknown ids fall back to Minimal. */
    val themePack: String = ThemePacks.DEFAULT_ID,
    /** Fold thinking/tool steps by default (including while streaming); can be turned off for full process view. */
    val autoFoldProcess: Boolean = true,
    /** Remembered progressive drawer stop: 0=Closed, 1=Rail, 2=Full. */
    val drawerStop: Int = 0,
    /** User-defined theme packs (name + accent seed); stored locally as JSON, never synced. */
    val customThemePacks: List<CustomThemePack> = emptyList(),
    /** Global UI text scale (0.9 / 1.0 / 1.15 / 1.3); a custom theme pack may override it. */
    val fontScale: Float = 1f,
    val workDetails: WorkDetails = WorkDetails.Standard,
    val busySend: BusySend = BusySend.Steer,
    /** Q-35: show a plain-language explanation on approval cards (original parameters stay visible). */
    val plainApprovals: Boolean = false,
    /** Soft touch / sound feedback (button tick, send, result and ask cues); both channels are optional. */
    val soundFeedback: Boolean = true,
    val hapticFeedback: Boolean = true,
    /** #15: automatically translate expanded reasoning that is not in the UI language. */
    val autoTranslateThinking: Boolean = false,
    /** Turn navigator style: right-edge dashes, integrated left edge line, or off. */
    val turnRailStyle: io.github.jackwener.dsh.core.designsystem.TurnRailStyle =
        io.github.jackwener.dsh.core.designsystem.TurnRailStyle.Edge,
    /** Q-27②: optional Dual-LLM isolation tier (default off, user opt-in). */
    val isolationMode: io.github.jackwener.dsh.core.capability.QuarantinePolicy.Mode =
        io.github.jackwener.dsh.core.capability.QuarantinePolicy.Mode.OFF,
    /** Global default for the free-form shell/ADB/Termux "full capability" policy; a conversation can override it. */
    val defaultFullCapability: Boolean = false,
    /** Q-27②: quarantined model route; null/null = the engine's default model. */
    val quarantineProvider: String? = null,
    val quarantineModel: String? = null,
    /** Q-27②: saved reasoning level for the quarantined model; null = lowest. */
    val quarantineEffort: String? = null,
    /** New conversations start in Ask; full access is an explicit, confirmed choice. */
    val defaultPreset: PermissionPreset = PermissionPreset.Ask,
    /** 允许其他 App 调用: whether the exported RUN_TASK entry accepts tasks from other apps. Off by default. */
    val allowExternalApps: Boolean = false,
    /** 唤起助手时直接语音输入: the assistant gesture opens the quick panel already listening. */
    val voiceOnAssist: Boolean = true,
    /** 在后台屏操作 App: with Shizuku, apps the agent opens run on its own virtual screen (AgentScreen). */
    val agentScreen: Boolean = true,
    /** 手机操控通道: Auto / Shizuku / ADB / Accessibility. A preference, never an approval shortcut. */
    val controlMode: io.github.jackwener.dsh.core.platform.ControlMode =
        io.github.jackwener.dsh.core.platform.ControlMode.Auto,
    /** 任务结束后自动总结经验: after a turn that worked in an app, one short model call distills App 经验 notes. */
    val reflectExperience: Boolean = true,
    /** Inject a frozen snapshot of the user's on-device memory into the first prompt of local sessions. */
    val memoryEnabled: Boolean = true,
    /** Automation shadow mode: rules fire and are recorded, but no tools or agent turns run. */
    val shadowMode: Boolean = false,
    /** Master pause for every automation rule; manual conversations and approvals stay available. */
    val automationPaused: Boolean = false,
    /** Third-party OpenAI-compatible providers (keys live in SecretStore, never here). */
    val providers: List<ProviderConfig> = emptyList(),
    /** Third-party 推理强度 per route + model ([ReasoningLevels.key] → level id); absent = the model's default. */
    val reasoningChoices: Map<String, String> = emptyMap(),
    /** Each third-party model's levels as the engine last reported them (refreshed at every engine start). */
    val reasoningCatalog: Map<String, ModelReasoning> = emptyMap(),
    /**
     * The engine's model directory as it last answered (`android/models/list`): the routes plugins registered
     * in the engine and the models they list, which the app shows without a provider entry of its own. Kept so
     * a conversation saved on such a model survives a restart, before the new process has asked again.
     */
    val engineCatalog: EngineCatalog = EngineCatalog.Empty,
    /** The user's prices of the DeepSeek models (#91, by model id); third-party ones live in [ProviderConfig.limits]. */
    val deepseekPrices: Map<String, ModelPrice> = emptyMap(),
    /** The user's own session modes (设置 → 会话模式); the built-ins live in [SessionModes]. */
    val modes: List<SessionMode> = emptyList(),
    /** 插件下载源 (设置 → 扩展): read by the engine's plugin-manager row at start. */
    val pluginRegistry: RegistryMode = RegistryMode.Auto,
    val pluginRegistryCustom: String = "",
    /** MCP servers (设置 → 扩展 → MCP 服务); header values live in SecretStore. */
    val mcpServers: List<McpServer> = emptyList(),
    /** Plugin updates found by the last check: the 扩展 entry's badge. */
    val extUpdateBadge: Int = 0,
    /** 自动检查更新: a background check for a new DSH release at most once a day (core/update/AppUpdater). */
    val autoUpdateCheck: Boolean = true,
    /** 自动生成对话标题 (#89): a model names a conversation after its first reply; off = it keeps dsh's title from its first words. */
    val autoTitle: Boolean = true,
    /** 标题模型 (#89): "" = DeepSeek, else a provider's route id; null = the conversation's own model. */
    val titleProvider: String? = null,
    val titleModel: String? = null,
    /** 推理等级 of the title call (#89, SessionTitles): null = the lowest level. */
    val titleEffort: String? = null,
    /** 引擎启动参数 (#66): extra Node options merged into NODE_OPTIONS at every engine start (EngineRuntimeEnv). */
    val engineNodeOptions: String = "",
    /** 兼容模式 (#66): the engine runs with [EngineRuntimeEnv.COMPAT_OPTIONS]. null = automatic (on after repeated native crashes, [engineCompatAutoAt]). */
    val engineCompat: Boolean? = null,
    /** When the app turned 兼容模式 on by itself (epoch ms; 0 = it has not). */
    val engineCompatAutoAt: Long = 0,
    /** 引擎常驻 (#52): the engine stays up (foreground service) instead of stopping when idle. Off by default. */
    val engineKeepAlive: Boolean = false,
    /** A plugin ran a background session (heartbeat, bot) at some point: 设置 → 扩展 may suggest [engineKeepAlive]. */
    val pluginBackgroundSeen: Boolean = false,
    /** The user chose 跳过/稍后再选 on the first-run credential page: go straight to home from then on. Does not fake a credential. */
    val onboardingSkipped: Boolean = false,
    /** User-ratified exact calls (tool + digests, no raw arguments) allowed without a card. */
    val approvedCalls: List<io.github.jackwener.dsh.core.session.ApprovedCall> = emptyList(),
    /** Real-time user authority: one tap suspends all experience-based auto-allow without deleting history. */
    val experienceEnabled: Boolean = true,
    /** Local audit of security/privacy setting changes (bounded summaries, no sensitive values). */
    val securityChanges: List<SecurityChange> = emptyList(),
) {
    /** Built-in then user modes, in display order. */
    val allModes: List<SessionMode> get() = SessionModes.all(modes)
    fun mode(id: String?): SessionMode = SessionModes.resolve(id, modes)

    val enabledGroups: Set<ToolGroup> get() = ToolGroup.entries.toSet() - disabledGroups
    /** The effective selection (falls back to DeepSeek when the provider/model is gone or disabled). */
    val choice: ModelChoice get() = resolveChoice(provider, model, providers, engineCatalog)

    /** The selected third-party model's reasoning selector (null for DeepSeek, or while unknown). */
    val reasoning: ModelReasoning? get() {
        val c = choice
        val p = c.provider
        return when {
            c.isDeepSeek -> null
            p != null -> ReasoningLevels.of(p, c.model, reasoningCatalog)
            else -> ReasoningLevels.of(c.routeProvider, c.model, reasoningCatalog)
        }
    }
    /** The saved 推理强度 of the selected third-party model, null = its default. */
    val reasoningChoice: String? get() = if (choice.isDeepSeek) null else reasoningChoices[ReasoningLevels.key(choice.routeProvider, choice.model)]
    /** The level the selected third-party route sends: the saved one while the model offers it, else none. */
    val reasoningEffort: String? get() = ReasoningLevels.effective(reasoning, reasoningChoice)
    /** 兼容模式 in effect: the user's choice, else whether repeated native crashes turned it on (#66). */
    val engineCompatOn: Boolean get() = engineCompat ?: (engineCompatAutoAt > 0)
    /** The extra Node options the engine starts with: 兼容模式's, then the user's own (EngineRuntimeEnv). */
    val engineExtraNodeOptions: String get() = (EngineRuntimeEnv.COMPAT_OPTIONS.takeIf { engineCompatOn }.orEmpty() + listOfNotNull(engineNodeOptions.ifBlank { null })).joinToString(" ")

    companion object { const val DEFAULT_MODEL = "deepseek-flash" }
}

private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
private val providerList = ListSerializer(ProviderConfig.serializer())
private val modeList = ListSerializer(SessionMode.serializer())
private val mcpList = ListSerializer(McpServer.serializer())
private val choiceMap = MapSerializer(String.serializer(), String.serializer())
private val patternMap = MapSerializer(String.serializer(), ListSerializer(String.serializer()))
private val approvedCallList = ListSerializer(io.github.jackwener.dsh.core.session.ApprovedCall.serializer())
private val catalogMap = MapSerializer(String.serializer(), ModelReasoning.serializer())
private val priceMap = MapSerializer(String.serializer(), ModelPrice.serializer())
private val customPackList = ListSerializer(CustomThemePack.serializer())

private fun decodePatternMap(raw: String?): Map<String, List<String>> =
    raw?.let { runCatching { json.decodeFromString(patternMap, it) }.getOrNull() } ?: emptyMap()
private val safRootList = ListSerializer(io.github.jackwener.dsh.core.capability.tools.SafRoot.serializer())

@Singleton
class SettingsRepository @Inject constructor(@ApplicationContext private val context: Context) {
    private object K {
        val provider = stringPreferencesKey("provider")
        val providers = stringPreferencesKey("providers_json")
        val modes = stringPreferencesKey("session_modes_json")
        val model = stringPreferencesKey("model")
        val effort = stringPreferencesKey("effort")
        val disabledGroups = stringSetPreferencesKey("disabled_groups")
        val notifBlocked = stringSetPreferencesKey("notif_blocked")
        val screenBlocked = stringSetPreferencesKey("screen_blocked")
        val screenRedact = stringSetPreferencesKey("screen_redact")
        val screenRedactByApp = stringPreferencesKey("screen_redaction_by_app_json")
        val safRoots = stringPreferencesKey("saf_roots_json")
        val ball = booleanPreferencesKey("floating_ball")
        val ballStatus = booleanPreferencesKey("ball_status")
        val ballMini = booleanPreferencesKey("ball_mini")
        val ballSize = stringPreferencesKey("ball_size")
        val ballOpacity = stringPreferencesKey("ball_opacity")
        val proactiveEnabled = booleanPreferencesKey("proactive_enabled")
        val proactiveNever = stringSetPreferencesKey("proactive_never")
        val proactiveStats = stringPreferencesKey("proactive_stats_json")
        val dailyTokens = longPreferencesKey("daily_tokens")
        val sessionTokens = longPreferencesKey("session_tokens")
        val theme = stringPreferencesKey("theme")
        val themePack = stringPreferencesKey("theme_pack")
        val customThemePacks = stringPreferencesKey("custom_theme_packs")
        val fontScale = stringPreferencesKey("font_scale")
        val autoFoldProcess = booleanPreferencesKey("auto_fold_process")
        val drawerStop = intPreferencesKey("drawer_stop")
        val workDetails = stringPreferencesKey("work_details")
        val busySend = stringPreferencesKey("busy_send")
        val plainApprovals = booleanPreferencesKey("plain_approvals")
        val soundFeedback = booleanPreferencesKey("sound_feedback")
        val hapticFeedback = booleanPreferencesKey("haptic_feedback")
        val autoTranslateThinking = booleanPreferencesKey("auto_translate_thinking")
        val dualLlmIsolation = booleanPreferencesKey("dual_llm_isolation")
        val isolationMode = stringPreferencesKey("isolation_mode")
        val turnRailStyle = stringPreferencesKey("turn_rail_style")
        val defaultFullCapability = booleanPreferencesKey("default_full_capability")
        val quarantineProvider = stringPreferencesKey("quarantine_provider")
        val quarantineModel = stringPreferencesKey("quarantine_model")
        val quarantineEffort = stringPreferencesKey("quarantine_effort")
        val preset = stringPreferencesKey("default_preset")
        val externalApps = booleanPreferencesKey("allow_external_apps")
        val agentScreen = booleanPreferencesKey("agent_screen")
        val controlMode = stringPreferencesKey("control_mode")
        val reflect = booleanPreferencesKey("reflect_experience")
        val memoryEnabled = booleanPreferencesKey("memory_enabled")
        val shadowMode = booleanPreferencesKey("shadow_mode")
        val automationPaused = booleanPreferencesKey("automation_paused")
        val voiceOnAssist = booleanPreferencesKey("voice_on_assist")
        val pluginRegistry = stringPreferencesKey("plugin_registry_mode")
        val pluginRegistryCustom = stringPreferencesKey("plugin_registry_custom")
        val mcpServers = stringPreferencesKey("mcp_servers_json")
        val extUpdateBadge = intPreferencesKey("ext_update_badge")
        val autoUpdateCheck = booleanPreferencesKey("auto_update_check")
        val autoTitle = booleanPreferencesKey("auto_title")
        val titleProvider = stringPreferencesKey("title_provider")
        val titleModel = stringPreferencesKey("title_model")
        val titleEffort = stringPreferencesKey("title_effort")
        val engineKeepAlive = booleanPreferencesKey("engine_keep_alive")
        val engineNodeOptions = stringPreferencesKey("engine_node_options")
        // Key names from when 兼容模式 was `--jitless`.
        val engineCompat = booleanPreferencesKey("engine_jitless")
        val engineCompatAutoAt = longPreferencesKey("engine_jitless_auto_at")
        val pluginBackgroundSeen = booleanPreferencesKey("plugin_background_seen")
        val onboardingSkipped = booleanPreferencesKey("onboarding_skipped")
        val approvedCalls = stringPreferencesKey("approved_calls_json")
        val experienceEnabled = booleanPreferencesKey("experience_enabled")
        val reasoningChoices = stringPreferencesKey("reasoning_choices_json")
        val reasoningCatalog = stringPreferencesKey("reasoning_catalog_json")
        val engineCatalog = stringPreferencesKey("engine_catalog_json")
        val deepseekPrices = stringPreferencesKey("deepseek_prices_json")
        val securityChanges = stringPreferencesKey("security_changes")
        val docPositions = stringPreferencesKey("doc_positions_json")
    }

    @Volatile private var cached: Settings? = null

    /**
     * One decoded Settings for the whole process: DataStore emits on every write and toSettings()
     * parses every JSON column, so a cold flow here repeated that work for each of the dozens of
     * collectors (engine, capability hub, services, view models, Compose). StateFlow decodes once and
     * replays the latest value; [filterNotNull] keeps `first()` waiting for the real store, never
     * returning a default `Settings()` before DataStore has answered.
     */
    private val decoded: StateFlow<Settings?> = context.store.data
        .map { it.toSettings() }
        .onEach { cached = it } // synchronous access for UI paths that must capture before composition
        .stateIn(CoroutineScope(SupervisorJob() + Dispatchers.IO), SharingStarted.Eagerly, null)

    val settings: Flow<Settings> = decoded.filterNotNull()

    suspend fun current(): Settings = settings.first()

    fun currentCached(): Settings? = cached

    private fun Preferences.toSettings() = Settings(
        provider = this[K.provider] ?: "",
        providers = this[K.providers]?.let { runCatching { json.decodeFromString(providerList, it) }.getOrNull() } ?: emptyList(),
        modes = decodeModes(this[K.modes]),
        model = this[K.model] ?: Settings.DEFAULT_MODEL,
        effort = Effort.of(this[K.effort]),
        reasoningChoices = decodeChoices(this[K.reasoningChoices]),
        reasoningCatalog = this[K.reasoningCatalog]?.let { runCatching { json.decodeFromString(catalogMap, it) }.getOrNull() } ?: emptyMap(),
        engineCatalog = this[K.engineCatalog]?.let { runCatching { json.decodeFromString(EngineCatalog.serializer(), it) }.getOrNull() } ?: EngineCatalog.Empty,
        deepseekPrices = this[K.deepseekPrices]?.let { runCatching { json.decodeFromString(priceMap, it) }.getOrNull() } ?: emptyMap(),
        disabledGroups = this[K.disabledGroups]?.mapNotNull(ToolGroup::of)?.toSet() ?: emptySet(),
        notificationBlocked = this[K.notifBlocked] ?: emptySet(),
        screenBlocked = this[K.screenBlocked] ?: emptySet(),
        screenRedactionPatterns = (this[K.screenRedact] ?: emptySet()).sorted(),
        screenRedactionByApp = decodePatternMap(this[K.screenRedactByApp]),
        safRoots = this[K.safRoots]?.let { runCatching { json.decodeFromString(safRootList, it) }.getOrNull() } ?: emptyList(),
        floatingBall = this[K.ball] ?: false,
        ballStatus = this[K.ballStatus] ?: true,
        ballMini = this[K.ballMini] ?: true,
        ballSize = this[K.ballSize]?.let { v -> BallSize.entries.firstOrNull { it.name == v } } ?: BallSize.Medium,
        ballOpacity = this[K.ballOpacity]?.let { v -> BallOpacity.entries.firstOrNull { it.name == v } } ?: BallOpacity.Medium,
        proactiveEnabled = this[K.proactiveEnabled] ?: false,
        proactiveNever = this[K.proactiveNever] ?: emptySet(),
        proactiveStats = this[K.proactiveStats] ?: "",
        dailyTokenLimit = this[K.dailyTokens] ?: 0,
        sessionTokenLimit = this[K.sessionTokens] ?: 0,
        theme = this[K.theme]?.let { v -> ThemeMode.entries.firstOrNull { it.name == v } } ?: ThemeMode.System,
        themePack = this[K.themePack] ?: ThemePacks.DEFAULT_ID,
        autoFoldProcess = this[K.autoFoldProcess] ?: true,
        drawerStop = (this[K.drawerStop] ?: 0).coerceIn(0, 2),
        customThemePacks = runCatching {
            this[K.customThemePacks]?.let { json.decodeFromString(customPackList, it) }
        }.getOrNull()?.let(ThemePacks::sanitizeCustom) ?: emptyList(),
        fontScale = (this[K.fontScale]?.toFloatOrNull() ?: 1f).coerceIn(0.85f, 2f),
        workDetails = this[K.workDetails]?.let { v -> WorkDetails.entries.firstOrNull { it.name == v } } ?: WorkDetails.Standard,
        busySend = this[K.busySend]?.let { v -> BusySend.entries.firstOrNull { it.name == v } } ?: BusySend.Steer,
        plainApprovals = this[K.plainApprovals] ?: false,
        soundFeedback = this[K.soundFeedback] ?: true,
        hapticFeedback = this[K.hapticFeedback] ?: true,
        autoTranslateThinking = this[K.autoTranslateThinking] ?: false,
        turnRailStyle = this[K.turnRailStyle]?.let(io.github.jackwener.dsh.core.designsystem.TurnRailStyle::of)
            ?: io.github.jackwener.dsh.core.designsystem.TurnRailStyle.Edge,
        // Legacy boolean upgraded to the standard tier; new installs use the string key.
        isolationMode = this[K.isolationMode]?.let(io.github.jackwener.dsh.core.capability.QuarantinePolicy.Mode::of)
            ?: if (this[K.dualLlmIsolation] == true) io.github.jackwener.dsh.core.capability.QuarantinePolicy.Mode.STANDARD
            else io.github.jackwener.dsh.core.capability.QuarantinePolicy.Mode.OFF,
        defaultFullCapability = this[K.defaultFullCapability] ?: false,
        quarantineProvider = this[K.quarantineProvider],
        quarantineModel = this[K.quarantineModel],
        quarantineEffort = this[K.quarantineEffort],
        defaultPreset = PermissionPreset.of(this[K.preset]),
        allowExternalApps = this[K.externalApps] ?: false,
        agentScreen = this[K.agentScreen] ?: true,
        controlMode = io.github.jackwener.dsh.core.platform.ControlMode.of(this[K.controlMode]),
        reflectExperience = this[K.reflect] ?: true,
        shadowMode = this[K.shadowMode] ?: false,
        automationPaused = this[K.automationPaused] ?: false,
        memoryEnabled = this[K.memoryEnabled] ?: true,
        voiceOnAssist = this[K.voiceOnAssist] ?: true,
        pluginRegistry = RegistryMode.of(this[K.pluginRegistry]),
        pluginRegistryCustom = this[K.pluginRegistryCustom] ?: "",
        mcpServers = decodeMcp(this[K.mcpServers]),
        extUpdateBadge = this[K.extUpdateBadge] ?: 0,
        autoUpdateCheck = this[K.autoUpdateCheck] ?: true,
        autoTitle = this[K.autoTitle] ?: true,
        titleProvider = this[K.titleProvider],
        titleModel = this[K.titleModel],
        titleEffort = this[K.titleEffort],
        engineKeepAlive = this[K.engineKeepAlive] ?: false,
        engineNodeOptions = this[K.engineNodeOptions] ?: "",
        engineCompat = this[K.engineCompat],
        engineCompatAutoAt = this[K.engineCompatAutoAt] ?: 0,
        pluginBackgroundSeen = this[K.pluginBackgroundSeen] ?: false,
        onboardingSkipped = this[K.onboardingSkipped] ?: false,
        approvedCalls = this[K.approvedCalls]?.let {
            runCatching { json.decodeFromString(approvedCallList, it) }.getOrNull()
        }?.take(io.github.jackwener.dsh.core.session.ApprovedCalls.MAX) ?: emptyList(),
        experienceEnabled = this[K.experienceEnabled] != false,
        securityChanges = SecurityChangeLog.parse(this[K.securityChanges]),
    )

    private fun MutablePreferences.recordSecurity(key: String, summary: String) {
        val next = SecurityChangeLog.record(
            SecurityChangeLog.parse(this[K.securityChanges]),
            SecurityChange(System.currentTimeMillis(), key, summary),
        )
        this[K.securityChanges] = SecurityChangeLog.encode(next)
    }

    /** [provider] "" = DeepSeek. */
    suspend fun setModel(provider: String, model: String) = context.store.edit { it[K.provider] = provider; it[K.model] = model }
    suspend fun saveProvider(p: ProviderConfig) = context.store.edit {
        val cur = it[K.providers]?.let { s -> runCatching { json.decodeFromString(providerList, s) }.getOrNull() } ?: emptyList()
        val next = if (cur.any { c -> c.id == p.id }) cur.map { c -> if (c.id == p.id) p else c } else cur + p
        it[K.providers] = json.encodeToString(providerList, next)
    }
    /** Read-modify-write of one stored provider (no-op when it is gone), e.g. recording a test result. */
    suspend fun updateProvider(id: String, transform: (ProviderConfig) -> ProviderConfig) = context.store.edit {
        val cur = it[K.providers]?.let { s -> runCatching { json.decodeFromString(providerList, s) }.getOrNull() } ?: return@edit
        it[K.providers] = json.encodeToString(providerList, cur.map { c -> if (c.id == id) transform(c) else c })
    }
    suspend fun deleteProvider(id: String) = context.store.edit {
        val cur = it[K.providers]?.let { s -> runCatching { json.decodeFromString(providerList, s) }.getOrNull() } ?: emptyList()
        it[K.providers] = json.encodeToString(providerList, cur.filter { c -> c.id != id })
        if (it[K.provider] == id) { it[K.provider] = ""; it[K.model] = Settings.DEFAULT_MODEL }
        // A later provider may get the same route id: it starts from its models' defaults.
        it[K.reasoningChoices] = json.encodeToString(choiceMap, decodeChoices(it[K.reasoningChoices]).filterKeys { k -> !k.startsWith("$id/") })
        // Strip the deleted app provider from the cached engine catalog so it never reappears as a plugin route (#97).
        it[K.engineCatalog]?.let { raw -> runCatching { json.decodeFromString(EngineCatalog.serializer(), raw) }.getOrNull() }?.let { cat ->
            it[K.engineCatalog] = json.encodeToString(EngineCatalog.serializer(), EngineCatalog(cat.providers.filterNot { p -> p.id == id }))
        }
    }
    /** Adds or replaces a user mode (built-in ids are refused: built-ins are duplicated, not edited). */
    suspend fun saveMode(m: SessionMode) {
        require(SessionModes.builtIns.none { it.id == m.id }) { "built-in mode ${m.id} cannot be edited" }
        context.store.edit {
            val cur = decodeModes(it[K.modes])
            val mode = m.copy(builtIn = false, toolsVersion = SessionModes.TOOLS_VERSION)
            val next = if (cur.any { c -> c.id == m.id }) cur.map { c -> if (c.id == m.id) mode else c } else cur + mode
            it[K.modes] = json.encodeToString(modeList, next)
        }
    }
    suspend fun deleteMode(id: String) = context.store.edit {
        it[K.modes] = json.encodeToString(modeList, decodeModes(it[K.modes]).filter { c -> c.id != id })
    }
    suspend fun setEffort(effort: Effort) = context.store.edit { it[K.effort] = effort.id }
    /** 推理强度 of one third-party model; [level] null = the model's default. */
    suspend fun setReasoningChoice(provider: String, model: String, level: String?) = context.store.edit {
        it[K.reasoningChoices] = json.encodeToString(choiceMap, withChoice(decodeChoices(it[K.reasoningChoices]), provider, model, level))
    }
    /** The DeepSeek models' prices (#91); an absent model has none. */
    suspend fun setDeepSeekPrices(prices: Map<String, ModelPrice>) = context.store.edit { it[K.deepseekPrices] = json.encodeToString(priceMap, prices) }
    suspend fun setReasoningCatalog(catalog: Map<String, ModelReasoning>) = context.store.edit { it[K.reasoningCatalog] = json.encodeToString(catalogMap, catalog) }
    /** The engine's model directory (`android/models/list`), as it last answered. */
    suspend fun setEngineCatalog(catalog: EngineCatalog) = context.store.edit { it[K.engineCatalog] = json.encodeToString(EngineCatalog.serializer(), catalog) }
    suspend fun setGroupEnabled(group: ToolGroup, enabled: Boolean) = context.store.edit {
        val cur = it[K.disabledGroups] ?: emptySet()
        it[K.disabledGroups] = if (enabled) cur - group.id else cur + group.id
    }
    suspend fun setNotificationBlocked(apps: Set<String>) = context.store.edit {
        it[K.notifBlocked] = apps
        it.recordSecurity("notificationBlocked", SecurityChangeLog.count(apps.size, "apps"))
    }
    suspend fun setScreenBlocked(apps: Set<String>) = context.store.edit {
        it[K.screenBlocked] = apps
        it.recordSecurity("screenBlocked", SecurityChangeLog.count(apps.size, "apps"))
    }
    suspend fun setScreenRedaction(patterns: Collection<String>) = context.store.edit {
        val normalized = ScreenPrivacy.normalizePatterns(patterns)
        it[K.screenRedact] = normalized.toSet()
        it.recordSecurity("screenRedaction", SecurityChangeLog.count(normalized.size, "patterns"))
    }
    /** Per-app redaction rules; an empty list removes the app's entry. */
    suspend fun setScreenRedactionForApp(pkg: String, patterns: Collection<String>) = context.store.edit { prefs ->
        val cur = decodePatternMap(prefs[K.screenRedactByApp]).toMutableMap()
        val normalized = ScreenPrivacy.normalizePatterns(patterns)
        if (normalized.isEmpty()) cur.remove(pkg) else cur[pkg] = normalized
        prefs[K.screenRedactByApp] = json.encodeToString(patternMap, cur)
        prefs.recordSecurity("screenRedactionByApp", "app rules: ${cur.size} apps, ${normalized.size} patterns")
    }
    /** SAF 白名单根：整表替换（注册表是唯一写者，见 SafRoots.grant / revoke）。 */
    suspend fun setSafRoots(roots: Collection<io.github.jackwener.dsh.core.capability.tools.SafRoot>) = context.store.edit {
        it[K.safRoots] = json.encodeToString(safRootList, roots.toList())
        it.recordSecurity("safRoots", SecurityChangeLog.count(roots.size, "roots"))
    }
    suspend fun setFloatingBall(on: Boolean) = context.store.edit { it[K.ball] = on }
    suspend fun setBallStatus(on: Boolean) = context.store.edit { it[K.ballStatus] = on }
    suspend fun setBallMini(on: Boolean) = context.store.edit { it[K.ballMini] = on }
    suspend fun setBallSize(v: BallSize) = context.store.edit { it[K.ballSize] = v.name }
    suspend fun setBallOpacity(v: BallOpacity) = context.store.edit { it[K.ballOpacity] = v.name }
    suspend fun setProactiveEnabled(on: Boolean) = context.store.edit { it[K.proactiveEnabled] = on }
    suspend fun setProactiveNever(pkgs: Set<String>) = context.store.edit { it[K.proactiveNever] = pkgs }
    suspend fun setProactiveStats(v: String) = context.store.edit { it[K.proactiveStats] = v }
    suspend fun setLimits(daily: Long, session: Long) = context.store.edit {
        it[K.dailyTokens] = daily; it[K.sessionTokens] = session
    }
    suspend fun setTheme(mode: ThemeMode) = context.store.edit { it[K.theme] = mode.name }
    suspend fun setThemePack(id: String) = context.store.edit { it[K.themePack] = id }
    suspend fun setAutoFoldProcess(enabled: Boolean) = context.store.edit { it[K.autoFoldProcess] = enabled }
    suspend fun setDrawerStop(ordinal: Int) = context.store.edit { it[K.drawerStop] = ordinal.coerceIn(0, 2) }
    suspend fun setCustomThemePacks(packs: List<CustomThemePack>) = context.store.edit {
        it[K.customThemePacks] = json.encodeToString(customPackList, ThemePacks.sanitizeCustom(packs))
    }
    suspend fun setFontScale(scale: Float) = context.store.edit { it[K.fontScale] = scale.coerceIn(0.85f, 2f).toString() }
    suspend fun setWorkDetails(v: WorkDetails) = context.store.edit { it[K.workDetails] = v.name }
    suspend fun setBusySend(v: BusySend) = context.store.edit { it[K.busySend] = v.name }
    suspend fun setPlainApprovals(on: Boolean) = context.store.edit { it[K.plainApprovals] = on }
    suspend fun setSoundFeedback(on: Boolean) = context.store.edit { it[K.soundFeedback] = on }
    suspend fun setHapticFeedback(on: Boolean) = context.store.edit { it[K.hapticFeedback] = on }
    suspend fun setAutoTranslateThinking(on: Boolean) = context.store.edit { it[K.autoTranslateThinking] = on }
    suspend fun setTurnRailStyle(style: io.github.jackwener.dsh.core.designsystem.TurnRailStyle) = context.store.edit {
        it[K.turnRailStyle] = style.id
    }
    suspend fun setIsolationMode(mode: io.github.jackwener.dsh.core.capability.QuarantinePolicy.Mode) = context.store.edit {
        it[K.isolationMode] = mode.id
        it.remove(K.dualLlmIsolation)
        it.recordSecurity("isolationMode", mode.id)
    }
    suspend fun setDefaultFullCapability(on: Boolean) = context.store.edit {
        it[K.defaultFullCapability] = on
        it.recordSecurity("defaultFullCapability", SecurityChangeLog.onOff(on))
    }
    suspend fun setQuarantineModel(provider: String?, model: String?) = context.store.edit {
        if (provider == null || model == null) { it.remove(K.quarantineProvider); it.remove(K.quarantineModel); it.remove(K.quarantineEffort) }
        else { it[K.quarantineProvider] = provider; it[K.quarantineModel] = model }
    }
    suspend fun setQuarantineEffort(level: String?) = context.store.edit {
        if (level == null) it.remove(K.quarantineEffort) else it[K.quarantineEffort] = level
    }
    suspend fun setDefaultPreset(p: PermissionPreset) = context.store.edit {
        it[K.preset] = p.id
        it.recordSecurity("defaultPreset", p.id)
    }
    suspend fun setAllowExternalApps(on: Boolean) = context.store.edit { it[K.externalApps] = on }
    suspend fun setAgentScreen(on: Boolean) = context.store.edit { it[K.agentScreen] = on }
    suspend fun setControlMode(mode: io.github.jackwener.dsh.core.platform.ControlMode) = context.store.edit { it[K.controlMode] = mode.id }
    suspend fun setReflectExperience(on: Boolean) = context.store.edit { it[K.reflect] = on }
    suspend fun setShadowMode(on: Boolean) = context.store.edit {
        it[K.shadowMode] = on
        it.recordSecurity("shadowMode", SecurityChangeLog.onOff(on))
    }
    suspend fun setAutomationPaused(on: Boolean) = context.store.edit {
        it[K.automationPaused] = on
        it.recordSecurity("automationPaused", SecurityChangeLog.onOff(on))
    }
    suspend fun setMemoryEnabled(on: Boolean) = context.store.edit {
        it[K.memoryEnabled] = on
        it.recordSecurity("memoryEnabled", SecurityChangeLog.onOff(on))
    }
    suspend fun setVoiceOnAssist(on: Boolean) = context.store.edit { it[K.voiceOnAssist] = on }
    suspend fun setAutoUpdateCheck(on: Boolean) = context.store.edit { it[K.autoUpdateCheck] = on }
    suspend fun setAutoTitle(on: Boolean) = context.store.edit { it[K.autoTitle] = on }
    /** null [model] = follow the conversation's model. Levels differ per model: 推理等级 starts over at the lowest. */
    suspend fun setTitleModel(provider: String?, model: String?) = context.store.edit {
        if (provider == null || model == null) { it.remove(K.titleProvider); it.remove(K.titleModel) } else { it[K.titleProvider] = provider; it[K.titleModel] = model }
        it.remove(K.titleEffort)
    }
    /** null = the lowest level. */
    suspend fun setTitleEffort(effort: String?) = context.store.edit { if (effort == null) it.remove(K.titleEffort) else it[K.titleEffort] = effort }
    suspend fun setEngineKeepAlive(on: Boolean) = context.store.edit { it[K.engineKeepAlive] = on }
    suspend fun setEngineNodeOptions(raw: String) = context.store.edit { it[K.engineNodeOptions] = raw.trim() }
    /** The user's 兼容模式 choice; it also ends an automatic one. */
    suspend fun setEngineCompat(on: Boolean) = context.store.edit { it[K.engineCompat] = on; it.remove(K.engineCompatAutoAt) }
    /** Repeated native crashes turned 兼容模式 on (only while the user has not chosen). */
    suspend fun setEngineCompatAuto(at: Long) = context.store.edit { if (it[K.engineCompat] == null) it[K.engineCompatAutoAt] = at }
    suspend fun setPluginBackgroundSeen() = context.store.edit { it[K.pluginBackgroundSeen] = true }
    /** 跳过首启引导: persist so later launches go straight to home. Does not create a credential. */
    suspend fun setOnboardingSkipped(on: Boolean) = context.store.edit { it[K.onboardingSkipped] = on }
    suspend fun setApprovedCalls(calls: List<io.github.jackwener.dsh.core.session.ApprovedCall>) =
        context.store.edit { it[K.approvedCalls] = json.encodeToString(approvedCallList, calls) }

    suspend fun setExperienceEnabled(enabled: Boolean) {
        context.store.edit {
            it[K.experienceEnabled] = enabled
            it.recordSecurity("experienceEnabled", SecurityChangeLog.onOff(enabled))
        }
    }

    // ── 扩展 ──
    suspend fun setPluginRegistry(mode: RegistryMode, custom: String) = context.store.edit {
        it[K.pluginRegistry] = mode.id; it[K.pluginRegistryCustom] = custom.trim()
        it.recordSecurity("pluginRegistry", mode.id)
    }
    suspend fun setExtUpdateBadge(n: Int) = context.store.edit { it[K.extUpdateBadge] = n }
    /** Adds or replaces the MCP server with [s]'s id. */
    suspend fun saveMcpServer(s: McpServer) = context.store.edit {
        val cur = decodeMcp(it[K.mcpServers])
        val next = if (cur.any { c -> c.id == s.id }) cur.map { c -> if (c.id == s.id) s else c } else cur + s
        it[K.mcpServers] = json.encodeToString(mcpList, next)
    }
    suspend fun updateMcpServer(id: String, transform: (McpServer) -> McpServer) = context.store.edit {
        it[K.mcpServers] = json.encodeToString(mcpList, decodeMcp(it[K.mcpServers]).map { c -> if (c.id == id) transform(c) else c })
    }
    suspend fun deleteMcpServer(id: String) = context.store.edit {
        it[K.mcpServers] = json.encodeToString(mcpList, decodeMcp(it[K.mcpServers]).filter { c -> c.id != id })
    }

    /** Last visible line per reader path (bounded to 64 entries); restores reading position across revisits. */
    suspend fun docPosition(path: String): Int =
        decodeDocPositions(context.store.data.first()[K.docPositions].orEmpty())[path] ?: 0

    suspend fun saveDocPosition(path: String, line: Int) = context.store.edit { prefs ->
        val next = (decodeDocPositions(prefs[K.docPositions].orEmpty()) + (path to line.coerceAtLeast(0))).let {
            if (it.size <= 64) it else it.toList().takeLast(64).toMap()
        }
        prefs[K.docPositions] = json.encodeToString(docPositionMap, next)
    }
}

private val docPositionMap = MapSerializer(String.serializer(), Int.serializer())

internal fun decodeDocPositions(raw: String?): Map<String, Int> =
    raw?.let { runCatching { json.decodeFromString(docPositionMap, it) }.getOrNull() } ?: emptyMap()

internal fun decodeChoices(raw: String?): Map<String, String> =
    raw?.let { runCatching { json.decodeFromString(choiceMap, it) }.getOrNull() } ?: emptyMap()

/** [choices] with [provider] + [model] set to [level] (null removes it: the model's default). */
internal fun withChoice(choices: Map<String, String>, provider: String, model: String, level: String?): Map<String, String> {
    val k = ReasoningLevels.key(provider, model)
    return if (level == null) choices - k else choices + (k to level)
}

internal fun decodeMcp(raw: String?): List<McpServer> =
    raw?.let { runCatching { json.decodeFromString(mcpList, it) }.getOrNull() } ?: emptyList()

/** Stored user modes; an unreadable value (a future format) reads as none rather than failing settings. */
internal fun decodeModes(raw: String?): List<SessionMode> =
    raw?.let { runCatching { json.decodeFromString(modeList, it) }.getOrNull() }?.map(SessionModes::migrate) ?: emptyList()

internal fun encodeModes(modes: List<SessionMode>): String = json.encodeToString(modeList, modes)
