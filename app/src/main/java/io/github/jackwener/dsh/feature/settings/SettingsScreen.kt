package io.github.jackwener.dsh.feature.settings

import android.content.Intent
import io.github.jackwener.dsh.feature.conversation.CommandFrequencyCard
import io.github.jackwener.dsh.core.engine.EngineRuntimeEnv
import io.github.jackwener.dsh.core.platform.AppLanguage
import io.github.jackwener.dsh.core.platform.adb.LocalAdbState
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.session.cacheHitRate
import io.github.jackwener.dsh.core.session.simulatePresetChange
import io.github.jackwener.dsh.core.data.BusySend
import io.github.jackwener.dsh.core.data.BallSize
import io.github.jackwener.dsh.core.data.BallOpacity
import io.github.jackwener.dsh.core.data.Effort
import io.github.jackwener.dsh.core.data.ThemeMode
import io.github.jackwener.dsh.core.data.WorkDetails
import io.github.jackwener.dsh.core.data.StorageUsageReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.github.jackwener.dsh.core.designsystem.dshBackground
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.findActivity
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.CodeCard
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.ModelSourceTabs
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.DTopBar
import io.github.jackwener.dsh.core.designsystem.DotKind
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.FilterPill
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.StateDot
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.engine.EngineState
import io.github.jackwener.dsh.core.model.PermissionPreset
import io.github.jackwener.dsh.core.provider.DEEPSEEK_MODELS
import io.github.jackwener.dsh.core.provider.ModelSources
import io.github.jackwener.dsh.core.provider.ReasoningLevels
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.feature.conversation.PresetUi
import io.github.jackwener.dsh.nav.AppNotesRoute
import io.github.jackwener.dsh.nav.EngineTabs
import io.github.jackwener.dsh.nav.ModeRoute
import io.github.jackwener.dsh.nav.ProviderRoute
import io.github.jackwener.dsh.nav.Route
import io.github.jackwener.dsh.nav.SectionRoute
import kotlinx.coroutines.launch

private fun openKeyPage(context: android.content.Context) {
    runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://platform.deepseek.com/api_keys")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
}

@Composable
fun isZh(): Boolean = LocalConfiguration.current.locales[0].language == "zh"

enum class SettingsSection(val label: Int, val icon: Int) {
    Account(R.string.acct_nav, R.drawable.dsw_user_outline), General(R.string.set_general, R.drawable.dsw_settings_outline),
    Model(R.string.set_model, R.drawable.dsw_data_outline),
    /** 管理能力 (B01 drill-down): the tool groups and the full-capability switch. */
    Agent(R.string.capability_manage, R.drawable.dsw_apps_add_outline),
    Extensions(R.string.set_extensions, R.drawable.dsw_cordis_plugin_outline),
    /** 远程主机 (#51): computers whose dsh the app drives over SSH. */
    Remote(R.string.set_remote, R.drawable.dsw_workspace_tree_outline),
    Modes(R.string.set_modes, R.drawable.dsw_agent_preset_outline),
    /** 记忆: user-level memory and task macros, distinct from per-app [AppNotesScreen]. */
    Memory(R.string.set_memory, R.drawable.dsw_database_outline),
    Usage(R.string.set_usage, R.drawable.dsw_gauge_outline),
    /** 能力与边界 (B01): the one capability entry in the index; Agent/Control are its drill-downs, Engine stays a home page. */
    Capability(R.string.capability_title, R.drawable.dsw_shield_outline),
    /** 手机操控: which channel drives the screen (Auto / Shizuku / ADB / Accessibility). */
    Control(R.string.set_control, R.drawable.dsw_fullscreen_outline),
    Privacy(R.string.set_privacy, R.drawable.dsw_perm_auto_review),
    /** 分应用隐私: every per-app setting in one channel, not piled into the main settings pages. */
    About(R.string.set_about, R.drawable.dsw_info_outline);
    companion object {
        /** null (blank / unknown) = the section index. 网页搜索 was folded into 能力. */
        fun of(name: String?): SettingsSection? =
            if (name.equals("WebSearch", true)) Agent else entries.firstOrNull { it.name.equals(name, true) }
    }
}

/**
 * A settings page: top bar (Back = up one level, the same as system Back) over one scrolling
 * column. Every settings page is its own destination (nav.Routes), so there is no in-page back logic.
 */
@Composable
fun SettingsPage(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().dshBackground().statusBarsPadding()) {
        DTopBar(title, onBack)
        // IME insets first so focused fields and their buttons stay above the keyboard.
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().imePadding()
                .verticalScroll(rememberScrollState()).navigationBarsPadding()
                .padding(horizontal = 16.dp).padding(top = 12.dp).padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                content()
            }
        }
    }
}

/** dsh settings on a phone: a section index (one card of rows with chevrons); each section is its own page. */
@Composable
fun SettingsIndexScreen(onBack: () -> Unit, open: (Route) -> Unit, vm: SettingsViewModel = hiltViewModel()) =
    SettingsPage(stringResource(R.string.settings), onBack) {
        SettingsIndex(vm.settings.collectAsStateWithLifecycle().value.extUpdateBadge, onOpen = open)
    }

/** The index groups, in scan order. v0.3: the device group keeps ONE capability entry — Agent/Control are
 *  能力与边界 drill-downs and the engine page stays reachable from home, never a first-level settings item. */
internal fun indexGroups(): List<Pair<Int, List<SettingsSection>>> = listOf(
    R.string.settings_group_common to listOf(SettingsSection.General, SettingsSection.Model, SettingsSection.Modes, SettingsSection.Memory),
    R.string.settings_group_device to listOf(SettingsSection.Capability, SettingsSection.Privacy),
    R.string.settings_group_extensions to listOf(SettingsSection.Extensions, SettingsSection.Remote),
    R.string.settings_group_account to listOf(SettingsSection.Account, SettingsSection.Usage, SettingsSection.About),
)

/** One settings section page; its sub-pages are opened with [open]. [onTop]: the current page (sheets show on one page only). */
@Composable
fun SettingsSectionScreen(section: SettingsSection, onBack: () -> Unit, open: (Route) -> Unit, onTop: Boolean = true, vm: SettingsViewModel = hiltViewModel()) =
    SettingsPage(stringResource(section.label), onBack) {
        when (section) {
            SettingsSection.Account -> {
                val hasKey by vm.hasKeyFlow.collectAsStateWithLifecycle()
                io.github.jackwener.dsh.feature.account.AccountSettingsSection(vm.account, usingApiKey = hasKey)
            }
            SettingsSection.General -> GeneralSection(vm) { open(ProviderRoute(preset = it)) }
            SettingsSection.Model -> ModelSection(vm) { open(ProviderRoute(it.takeUnless { id -> id == NEW_PROVIDER })) }
            SettingsSection.Agent -> AgentSection(vm, open)
            SettingsSection.Extensions -> io.github.jackwener.dsh.feature.extensions.ExtensionsSection(open, onTop)
            SettingsSection.Remote -> RemoteSection(hiltViewModel()) { open(io.github.jackwener.dsh.nav.RemoteHostRoute(it)) }
            SettingsSection.Modes -> ModesSection(vm) { open(ModeRoute(it.takeUnless { id -> id == NEW_MODE })) }
            SettingsSection.Memory -> MemorySection()
            SettingsSection.Usage -> UsageSection(vm)
            SettingsSection.Control -> ControlSection(vm, open)
            SettingsSection.Capability -> CapabilityBoundariesSection(open)
            SettingsSection.Privacy -> PrivacySection(open)
            SettingsSection.About -> AboutSection(vm, open)
        }
    }

/** 模型服务 → a provider: the preset picker (a preset opens the editor as the next level), or the editor; [onDone] returns to 模型服务. */
@Composable
fun ProviderScreen(route: ProviderRoute, onBack: () -> Unit, open: (Route) -> Unit, onDone: () -> Unit, vm: SettingsViewModel = hiltViewModel()) =
    SettingsPage(stringResource(R.string.prov_title), onBack) {
        ProviderPage(vm, route.id ?: NEW_PROVIDER, route.preset, onPreset = { open(ProviderRoute(preset = it)) }, onDone = onDone)
    }

/** 远程主机 → a host (edit), or a new one (null). */
@Composable
fun RemoteHostScreen(id: String?, onBack: () -> Unit, vm: RemoteViewModel = hiltViewModel()) =
    SettingsPage(stringResource(if (id == null) R.string.remote_add else R.string.remote_edit), onBack) { RemoteHostPage(vm, id, onDone = onBack) }

/** 会话模式 → a mode (view / edit / new); [onReplace] swaps this page for another mode (复制). */
@Composable
fun ModeScreen(route: ModeRoute, onBack: () -> Unit, onReplace: (String) -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val id = route.id ?: NEW_MODE
    val title = if (id == NEW_MODE) stringResource(R.string.mode_new)
        else if (io.github.jackwener.dsh.core.model.SessionModes.builtIns.any { it.id == id }) stringResource(R.string.mode_view_title) else stringResource(R.string.mode_edit_title)
    SettingsPage(title, onBack) { ModePage(vm, id, onDone = onBack, onOpen = onReplace) }
}

@Composable
private fun SettingsIndex(extUpdates: Int, onOpen: (Route) -> Unit) {
    val c = Dsh.colors
    var query by remember { mutableStateOf("") }
    // Ordered by how often the entry is used; the groups keep the index scannable without one long card.
    val groups = indexGroups()
    DInput(query, { query = it }, placeholder = stringResource(R.string.settings_search))
    val context = LocalContext.current
    val filtered = SettingsSearch.filterGroups(groups, labelOf = { context.getString(it.label) }, query = query)
    val entries = if (query.isBlank()) emptyList()
        else SettingsSearch.filterEntries(settingsEntries, { context.getString(it) }, query)
    if (filtered.isEmpty() && entries.isEmpty()) {
        SettingsGroupTitle(stringResource(R.string.settings_search_empty))
        return
    }
    if (entries.isNotEmpty()) {
        SettingsGroupTitle(stringResource(R.string.settings_search_items))
        SettingsCard {
            entries.forEachIndexed { i, e ->
                SettingsRow(stringResource(e.title), stringResource(e.label ?: e.section.label), divider = i > 0,
                    onClick = { onOpen(e.target()) },
                    leading = { DIcon(e.icon ?: e.section.icon, size = 18.dp, tint = c.labelSecondary) },
                    trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
            }
        }
    }
    filtered.forEach { (title, sections) ->
        SettingsGroupTitle(stringResource(title))
        SettingsCard {
            sections.forEachIndexed { i, s ->
                SettingsRow(stringResource(s.label), divider = i > 0, onClick = { onOpen(SectionRoute(s)) },
                    leading = { DIcon(s.icon, size = 18.dp, tint = c.labelSecondary) },
                    trailing = {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            // 扩展: "N 个可更新" (updates are never automatic, §7.3).
                            if (s == SettingsSection.Extensions && extUpdates > 0) Tag(stringResource(R.string.ext_updates_badge, extUpdates), Tone.Info)
                            DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary)
                        }
                    })
            }
        }
    }
}

/** Re-evaluates on every ON_RESUME (coming back from a system settings page). */
@Composable
internal fun resumeTick(): Int {
    val owner = LocalLifecycleOwner.current
    var tick by remember { mutableStateOf(0) }
    DisposableEffect(owner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) tick++ }
        owner.lifecycle.addObserver(obs); onDispose { owner.lifecycle.removeObserver(obs) }
    }
    return tick
}

/**
 * 存储访问（SAF 路线 B）：DSH 不再申请"所有文件访问"，文件工具只能读写用户在这里（或选工作目录时）
 * 授予的文件夹。系统对未授予的路径直接拒绝，这张卡片只展示与增删这些根。
 */
@Composable
private fun StorageAccessCard() {
    val c = Dsh.colors
    val context = LocalContext.current
    val store = remember { io.github.jackwener.dsh.core.capability.tools.safRootsStore(context) }
    val roots by store.roots.collectAsStateWithLifecycle()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null && store.grant(uri, io.github.jackwener.dsh.core.capability.tools.SafSource.User, "settings") == null)
            android.widget.Toast.makeText(context, R.string.set_storage_failed, android.widget.Toast.LENGTH_LONG).show()
    }
    SettingsGroupTitle(stringResource(R.string.set_storage_access))
    Text(stringResource(R.string.set_storage_access_desc), Modifier.padding(start = 4.dp, bottom = 8.dp), style = DshType.xs13, color = c.labelTertiary)
    SettingsCard {
        if (roots.isEmpty()) {
            SettingsRow(stringResource(R.string.set_storage_none), divider = false)
        } else roots.forEachIndexed { i, r ->
            SettingsRow(r.path, divider = i > 0, leading = { StateDot(DotKind.Done) },
                trailing = {
                    DButton(stringResource(R.string.set_storage_revoke), { store.revoke(r.uri) },
                        variant = BtnVariant.Outline, size = BtnSize.Sm)
                })
        }
        SettingsRow(stringResource(R.string.set_storage_add), divider = roots.isNotEmpty(),
            onClick = { runCatching { pick.launch(io.github.jackwener.dsh.core.platform.Workspace.storagePickerStart(context, roots.lastOrNull()?.path)) } },
            trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
    }
    Text(stringResource(R.string.set_storage_note), Modifier.padding(start = 4.dp, top = 8.dp), style = DshType.xxs12, color = c.labelTertiary)
}

@Composable
private fun GeneralSection(vm: SettingsViewModel, onAddProvider: (String) -> Unit) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val audit by vm.audit.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val tick = resumeTick()
    val canOverlay = remember(tick) { Settings.canDrawOverlays(context) }
    val isAssistant = remember(tick) { vm.isDefaultAssistant() }
    // The floating ball needs "display over other apps" first; it is only switched on once granted.
    var wantBall by rememberSaveable { mutableStateOf(false) }
    var pendingPreset by remember { mutableStateOf<PermissionPreset?>(null) }
    var previewSessionOnly by remember { mutableStateOf(false) }
    val currentSessionId by vm.currentSessionId.collectAsStateWithLifecycle()
    LaunchedEffect(canOverlay) { if (wantBall && canOverlay) { wantBall = false; vm.setBall(true) } }
    val openOverlay = {
        wantBall = true
        runCatching { context.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${context.packageName}"))) }
            .onFailure { runCatching { context.startActivity(PermissionCatalog.appDetails(context)) } }
        Unit
    }
    SettingsCard {
        SettingsRow(stringResource(R.string.set_permission), stringResource(R.string.set_permission_desc), divider = false, stacked = true) {
            Segmented(PermissionPreset.entries.map { stringResource(PresetUi.label(it)) }, s.defaultPreset.ordinal,
                { pendingPreset = PermissionPreset.entries[it] })
            val p = pendingPreset
            if (p != null && p != s.defaultPreset) {
                val scopeId = currentSessionId.takeIf { previewSessionOnly }
                val sim = remember(audit, p, s.defaultPreset, scopeId) {
                    simulatePresetChange(audit, s.defaultPreset, p, scopeId)
                }
                io.github.jackwener.dsh.core.designsystem.DDialog(
                    { pendingPreset = null }, stringResource(R.string.set_preset_preview_title),
                    buttons = {
                        DButton(stringResource(R.string.cancel), { pendingPreset = null }, variant = BtnVariant.Outline)
                        DButton(stringResource(R.string.apply), { vm.setDefaultPreset(p); pendingPreset = null; previewSessionOnly = false })
                    },
                ) {
                    Text(stringResource(R.string.set_preset_preview_body, sim.sampled,
                        stringResource(PresetUi.label(p)), sim.newlyAllowed, sim.newlyBlocked), style = DshType.xs13, color = Dsh.colors.labelSecondary)
                    if (currentSessionId != null) {
                        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterPill(stringResource(R.string.set_preset_preview_all), !previewSessionOnly) { previewSessionOnly = false }
                            FilterPill(stringResource(R.string.set_preset_preview_session), previewSessionOnly) { previewSessionOnly = true }
                        }
                    }
                    if (sim.affectedTools.isNotEmpty()) {
                        Text(stringResource(R.string.set_preset_preview_tools, sim.affectedTools.joinToString(", ")),
                            style = DshType.xxs12, color = Dsh.colors.labelTertiary)
                    }
                }
            }
        }
        SettingsRow(stringResource(R.string.set_appearance), stacked = true) {
            Segmented(listOf(stringResource(R.string.theme_light), stringResource(R.string.theme_dark), stringResource(R.string.theme_system)),
                when (s.theme) { ThemeMode.Light -> 0; ThemeMode.Dark -> 1; ThemeMode.System -> 2 },
                { vm.setTheme(listOf(ThemeMode.Light, ThemeMode.Dark, ThemeMode.System)[it]) })
        }
        ThemePackSettingsRow(vm)
        SettingsRow(stringResource(R.string.set_font_size), stringResource(R.string.set_font_size_desc), stacked = true) {
            val scales = listOf(0.9f, 1f, 1.15f, 1.3f)
            val labels = listOf(R.string.font_size_small, R.string.font_size_standard, R.string.font_size_large, R.string.font_size_xlarge)
                .map { stringResource(it) }
            val index = s.fontScale.let { v -> scales.indices.minByOrNull { kotlin.math.abs(scales[it] - v) } ?: 1 }
            Segmented(labels, index, { vm.setFontScale(scales[it]) })
        }
        // Floating-ball appearance lives with the other look-and-feel controls; its permission
        // switch stays in 入口点 because enabling it needs the overlay grant.
        if (s.floatingBall && canOverlay) SettingsRow(stringResource(R.string.ball_status_setting), stringResource(R.string.ball_status_setting_desc),
            trailing = { DSwitch(s.ballStatus, { vm.setBallStatus(it) }) })
        if (s.floatingBall && canOverlay && s.agentScreen) SettingsRow(stringResource(R.string.ball_mini_setting), stringResource(R.string.ball_mini_setting_desc),
            trailing = { DSwitch(s.ballMini, { vm.setBallMini(it) }) })
        if (s.floatingBall && canOverlay) SettingsRow(stringResource(R.string.ball_size_setting), stringResource(R.string.ball_size_setting_desc), stacked = true) {
            Segmented(listOf(stringResource(R.string.ball_size_small), stringResource(R.string.ball_size_medium), stringResource(R.string.ball_size_large)),
                s.ballSize.ordinal, { vm.setBallSize(BallSize.entries[it]) })
        }
        if (s.floatingBall && canOverlay) SettingsRow(stringResource(R.string.ball_opacity_setting), stringResource(R.string.ball_opacity_setting_desc), stacked = true) {
            Segmented(listOf(stringResource(R.string.ball_opacity_light), stringResource(R.string.ball_opacity_medium), stringResource(R.string.ball_opacity_solid)),
                s.ballOpacity.ordinal, { vm.setBallOpacity(BallOpacity.entries[it]) })
        }
        SettingsRow(stringResource(R.string.auto_fold_process), stringResource(R.string.auto_fold_process_desc),
            onClick = { vm.setAutoFoldProcess(!s.autoFoldProcess) }) {
            io.github.jackwener.dsh.core.designsystem.DSwitch(s.autoFoldProcess, { vm.setAutoFoldProcess(it) })
        }
        SettingsRow(stringResource(R.string.feedback_sound), stringResource(R.string.feedback_sound_desc),
            onClick = { vm.setSoundFeedback(!s.soundFeedback) }) {
            DSwitch(s.soundFeedback, vm::setSoundFeedback)
        }
        SettingsRow(stringResource(R.string.feedback_haptic), stringResource(R.string.feedback_haptic_desc),
            onClick = { vm.setHapticFeedback(!s.hapticFeedback) }) {
            DSwitch(s.hapticFeedback, vm::setHapticFeedback)
        }
        // In-app language picker (#40): 跟随系统 + the languages in locales_config (AppLanguage).
        val languages = remember { AppLanguage.supported(context) }
        val language = remember(tick) { AppLanguage.current(context) }
        SettingsRow(stringResource(R.string.set_language), stringResource(R.string.set_language_desc), stacked = true) {
            Segmented(listOf(stringResource(R.string.language_system)) + languages.map(AppLanguage::displayName), AppLanguage.selectedIndex(language, languages), { i ->
                context.findActivity()?.let { AppLanguage.set(it, if (i == 0) null else languages[i - 1]) }
            })
        }
        SettingsRow(stringResource(R.string.set_work_details), stringResource(R.string.set_work_details_desc), stacked = true) {
            Segmented(listOf(stringResource(R.string.details_compact), stringResource(R.string.details_standard), stringResource(R.string.details_detailed)),
                s.workDetails.ordinal, { vm.setWorkDetails(WorkDetails.entries[it]) })
        }
        SettingsRow(stringResource(R.string.turn_rail_style), stringResource(R.string.turn_rail_style_desc), divider = false, stacked = true)
        val rails = io.github.jackwener.dsh.core.designsystem.TurnRailStyle.entries
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)) {
            Segmented(listOf(stringResource(R.string.rail_right), stringResource(R.string.rail_edge), stringResource(R.string.rail_off)),
                rails.indexOf(s.turnRailStyle), { vm.setTurnRailStyle(rails[it]) }, modifier = Modifier.fillMaxWidth())
        }
        SettingsRow(stringResource(R.string.set_busy_send), stringResource(R.string.set_busy_send_desc), stacked = true) {
            Segmented(listOf(stringResource(R.string.busy_steer), stringResource(R.string.busy_queue),
                stringResource(R.string.busy_immediate)), BusySend.entries.indexOf(s.busySend),
                { vm.setBusySend(BusySend.entries[it]) })
        }
        SettingsRow(stringResource(R.string.plain_approvals), stringResource(R.string.plain_approvals_desc),
            trailing = { DSwitch(s.plainApprovals, vm::setPlainApprovals) })
    }
    SettingsGroupTitle(stringResource(R.string.set_entry_points))
    SettingsCard {
        val ballBlocked = (s.floatingBall || wantBall) && !canOverlay
        SettingsRow(stringResource(R.string.floating_ball), stringResource(if (ballBlocked) R.string.overlay_needed else R.string.floating_ball_desc), divider = false,
            onClick = if (ballBlocked) openOverlay else null,
            trailing = { DSwitch(s.floatingBall && canOverlay, { on -> if (on && !canOverlay) openOverlay() else { wantBall = false; vm.setBall(on) } }) })
        SettingsRow(stringResource(R.string.default_assistant), stringResource(R.string.default_assistant_desc), onClick = { vm.openAssistantSettings(context) },
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (isAssistant) Tag(stringResource(R.string.assistant_is_default), Tone.Success)
                    DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary)
                }
            })
        SettingsRow(stringResource(R.string.voice_on_assist), stringResource(R.string.voice_on_assist_desc),
            trailing = { DSwitch(s.voiceOnAssist, { vm.setVoiceOnAssist(it) }) })
        VoiceServiceRow(tick, s.providers, onAddProvider)
        SettingsRow(stringResource(R.string.allow_external_apps), stringResource(R.string.allow_external_apps_desc),
            trailing = { DSwitch(s.allowExternalApps, { vm.setAllowExternalApps(it) }) })
    }
}

/** 语音识别: what voice input uses on this phone (#81); without any recognizer, the way to a transcription provider. */
@Composable
private fun VoiceServiceRow(tick: Int, providers: List<io.github.jackwener.dsh.core.provider.ProviderConfig>, onAddProvider: (String) -> Unit) {
    val context = LocalContext.current
    val system = remember(tick) {
        if (android.os.Build.VERSION.SDK_INT >= 31 && runCatching { android.speech.SpeechRecognizer.isOnDeviceRecognitionAvailable(context) }.getOrDefault(false)) ""
        else io.github.jackwener.dsh.feature.voice.Recognizers.best(context)?.let { c ->
            runCatching { context.packageManager.getApplicationInfo(c.packageName, 0).loadLabel(context.packageManager).toString() }.getOrDefault(c.packageName)
        }
    }
    val cloud = remember(providers) { io.github.jackwener.dsh.core.provider.SpeechToText.pick(providers) }
    val desc = when {
        system == "" -> stringResource(R.string.voice_service_on_device)
        system != null -> stringResource(R.string.voice_service_system, system)
        cloud != null -> stringResource(R.string.voice_service_cloud, cloud.provider.name, cloud.model)
        else -> stringResource(R.string.voice_service_none)
    }
    val none = system == null && cloud == null
    SettingsRow(stringResource(R.string.voice_service), desc, onClick = if (none) ({ onAddProvider("siliconflow") }) else null,
        trailing = if (none) ({ DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = Dsh.colors.labelTertiary) }) else null)
}

@Composable
private fun ModelSection(vm: SettingsViewModel, onProvider: (String) -> Unit) {
    val c = Dsh.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    val hasKey by vm.hasKeyFlow.collectAsStateWithLifecycle()
    val status by vm.keyStatus.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var key by remember { mutableStateOf("") }
    val masked = remember(hasKey) { vm.maskedKey }
    // dsh provider card: grey fill, API key field, Cancel / Apply.
    Column(Modifier.fillMaxWidth().clip(Radius.lg).background(c.bgModule).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            io.github.jackwener.dsh.core.designsystem.Whale(width = 20.dp)
            Spacer(Modifier.width(8.dp))
            Text("DeepSeek", Modifier.weight(1f), style = DshType.s14m, color = c.labelPrimary)
            Tag(stringResource(if (hasKey) R.string.key_connected else R.string.key_missing), if (hasKey) Tone.Success else Tone.Warn)
        }
        Text(stringResource(R.string.api_key_label), style = DshType.xs13m, color = c.labelSecondary)
        DInput(key, { key = it }, placeholder = masked ?: "sk-…", secret = true, keyboardType = KeyboardType.Password)
        when (status) {
            null -> {}
            "checking" -> Text(stringResource(R.string.key_checking), style = DshType.xxs12, color = c.labelTertiary)
            else -> Text(stringResource(R.string.key_invalid, status!!), style = DshType.xxs12, color = c.error)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.key_get), Modifier.weight(1f).clip(Radius.sm).clickable { openKeyPage(context) }.padding(vertical = 4.dp),
                style = DshType.xs13, color = c.link)
            if (hasKey) DButton(stringResource(R.string.key_clear), { vm.clearKey() }, variant = BtnVariant.Outline, size = BtnSize.Sm)
            if (key.isNotEmpty()) DButton(stringResource(R.string.cancel), { key = "" }, variant = BtnVariant.Outline, size = BtnSize.Sm)
            DButton(stringResource(R.string.apply), { scope.launch { if (vm.saveKey(key) == null) key = "" } }, size = BtnSize.Sm, enabled = key.isNotBlank())
        }
        // 模型价格 (#91): for the conversation's cost estimate, whichever credential (key or account) runs it.
        DeepSeekPrices(vm)
    }
    ProvidersCard(vm, onProvider)
    DefaultModelCard(vm)
    TitleCard(vm)
}

@Composable
private fun AgentSection(vm: SettingsViewModel, open: (Route) -> Unit) {
    val c = Dsh.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var confirmDefaultFullCapability by remember { mutableStateOf(false) }
    SettingsGroupTitle(stringResource(R.string.set_capabilities))
    Text(stringResource(R.string.set_capabilities_desc), Modifier.padding(start = 4.dp, bottom = 8.dp), style = DshType.xs13, color = c.labelTertiary)
    SettingsCard {
        ToolGroup.entries.forEachIndexed { i, g ->
            val (title, desc) = groupLabel(g)
            SettingsRow(stringResource(title), stringResource(desc), divider = i > 0, trailing = { DSwitch(g in s.enabledGroups, { vm.setGroup(g, it) }) })
        }
    }
    SettingsCard(Modifier.padding(top = 8.dp)) {
        SettingsRow(stringResource(R.string.default_full_capability), stringResource(R.string.default_full_capability_desc), divider = true,
            trailing = { DSwitch(s.defaultFullCapability, { if (it) confirmDefaultFullCapability = true else vm.setDefaultFullCapability(false) }) })
        // The switch only changes consent; this row names the first missing channel dependency so
        // "the switch did nothing" is explained by the actual state instead of guesswork.
        val (_, shell) = rememberShellState()
        val shellLabel = shellStateLabel(context, shell)
        val shellHint = shellStateHint(context, shell)
        val readiness = if (shellHint != null) stringResource(R.string.full_cap_readiness_blocked, shellLabel, shellHint)
        else stringResource(R.string.full_cap_readiness_ready, shellLabel)
        SettingsRow(stringResource(R.string.full_cap_readiness), readiness, divider = true)
        // The agent's working directory in the system Files app (#76).
        SettingsRow(stringResource(R.string.workspace_open), stringResource(R.string.workspace_open_desc), divider = false, onClick = {
            if (!io.github.jackwener.dsh.core.platform.Workspace.openInFiles(context))
                android.widget.Toast.makeText(context, R.string.workspace_no_files_app, android.widget.Toast.LENGTH_LONG).show()
        }, trailing = { DIcon(R.drawable.dsw_folder_open_outline, size = 14.dp, tint = c.labelTertiary) })
    }
    if (confirmDefaultFullCapability) io.github.jackwener.dsh.core.designsystem.RiskConfirmDialog(
        stringResource(R.string.default_full_capability_confirm_title),
        stringResource(R.string.default_full_capability_confirm_body),
        stringResource(R.string.default_full_capability_confirm_check),
        stringResource(R.string.default_full_capability_confirm_ok),
        stringResource(R.string.cancel),
        onConfirm = { confirmDefaultFullCapability = false; vm.setDefaultFullCapability(true) },
        onDismiss = { confirmDefaultFullCapability = false },
    )
    SettingsGroupTitle(stringResource(R.string.set_agent_loop))
    SettingsCard {
        var daily by remember(s.dailyTokenLimit) { mutableStateOf(if (s.dailyTokenLimit > 0) s.dailyTokenLimit.toString() else "") }
        var session by remember(s.sessionTokenLimit) { mutableStateOf(if (s.sessionTokenLimit > 0) s.sessionTokenLimit.toString() else "") }
        SettingsRow(stringResource(R.string.session_limit), stringResource(R.string.limit_hint), divider = false, stacked = true) {
            DInput(session, { session = it.filter(Char::isDigit) }, placeholder = "0", keyboardType = KeyboardType.Number)
        }
        SettingsRow(stringResource(R.string.daily_limit), stringResource(R.string.limit_hint), stacked = true) {
            DInput(daily, { daily = it.filter(Char::isDigit) }, placeholder = "0", keyboardType = KeyboardType.Number)
        }
        Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.CenterEnd) {
            DButton(stringResource(R.string.save), {
                vm.setLimits(daily.toLongOrNull() ?: 0, session.toLongOrNull() ?: 0)
                android.widget.Toast.makeText(context, R.string.saved, android.widget.Toast.LENGTH_SHORT).show()
            }, size = BtnSize.Sm)
        }
    }
    WebSection(vm)
}

internal fun groupLabel(g: ToolGroup) = when (g) {
    ToolGroup.Files -> R.string.grp_files to R.string.grp_files_desc
    ToolGroup.Apps -> R.string.grp_apps to R.string.grp_apps_desc
    ToolGroup.Screen -> R.string.grp_screen to R.string.grp_screen_desc
    ToolGroup.System -> R.string.grp_system to R.string.grp_system_desc
    ToolGroup.Notifications -> R.string.grp_notif to R.string.grp_notif_desc
    ToolGroup.Comms -> R.string.grp_comms to R.string.grp_comms_desc
    ToolGroup.Media -> R.string.grp_media to R.string.grp_media_desc
    ToolGroup.Clipboard -> R.string.grp_clip to R.string.grp_clip_desc
    ToolGroup.Browser -> R.string.grp_browser to R.string.grp_browser_desc
    ToolGroup.Rules -> R.string.grp_rules to R.string.grp_rules_desc
}

@Composable
private fun WebSection(vm: SettingsViewModel) {
    val s by vm.settings.collectAsStateWithLifecycle()
    val hasKey by vm.hasKeyFlow.collectAsStateWithLifecycle()
    // Mirrors EngineManager.webSearch: DeepSeek search needs the API key, or the account while a DeepSeek model is in use.
    val search = hasKey || s.choice.isDeepSeek
    SettingsGroupTitle(stringResource(R.string.set_web_group))
    SettingsCard {
        SettingsRow(stringResource(R.string.web_search_title), stringResource(if (search) R.string.web_search_desc else R.string.web_search_off_desc), divider = false,
            trailing = { if (search) Tag(stringResource(R.string.enabled), Tone.Success) else Tag(stringResource(R.string.web_search_needs_key), Tone.Warn) })
        SettingsRow(stringResource(R.string.web_fetch_title), stringResource(R.string.web_fetch_desc), trailing = { Tag(stringResource(R.string.enabled), Tone.Success) })
    }
}

@Composable
private fun UsageSection(vm: SettingsViewModel) {
    val c = Dsh.colors
    val usage by vm.usage.collectAsStateWithLifecycle()
    val s by vm.settings.collectAsStateWithLifecycle()
    val today = usage.firstOrNull { it.day == java.time.LocalDate.now().toString() }
    SettingsGroupTitle(stringResource(R.string.usage_today))
    val frequency by vm.frequency.collectAsStateWithLifecycle()
    CommandFrequencyCard(frequency, stringResource(R.string.freq_card_scope_all))
    SettingsCard {
        Row(Modifier.padding(16.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            Stat(stringResource(R.string.usage_input), Fmt.tokens(today?.inputTokens ?: 0))
            Stat(stringResource(R.string.usage_cached), Fmt.tokens(today?.cachedTokens ?: 0))
            Stat(stringResource(R.string.usage_output), Fmt.tokens(today?.outputTokens ?: 0))
        }
        // Overall (every recorded day) and today's, labelled as such (#76: today's alone read as the overall rate).
        val total by vm.usageTotal.collectAsStateWithLifecycle()
        val overallHit = total?.let { cacheHitRate(it.cachedTokens, it.inputTokens) }
        val todayHit = today?.let { cacheHitRate(it.cachedTokens, it.inputTokens) }
        if (overallHit != null || todayHit != null) SettingsRow(stringResource(R.string.usage_cache_hit), listOfNotNull(
            overallHit?.let { stringResource(R.string.usage_cache_hit_overall, Fmt.percent(it)) },
            todayHit?.let { stringResource(R.string.usage_cache_hit_today, Fmt.percent(it)) }).joinToString(" · "))
        if (s.dailyTokenLimit > 0) SettingsRow(stringResource(R.string.daily_limit), Fmt.tokens(s.dailyTokenLimit))
    }
    SettingsGroupTitle(stringResource(R.string.usage_30d))
    SettingsCard {
        val max = usage.maxOfOrNull { it.inputTokens + it.outputTokens }?.coerceAtLeast(1) ?: 1
        if (usage.isEmpty()) SettingsRow(stringResource(R.string.usage_none), divider = false)
        usage.forEachIndexed { i, u ->
            Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                val day = remember(u.day) { runCatching { java.time.LocalDate.parse(u.day) }.getOrNull() }
                Row { Text(day?.let { stringResource(R.string.date_md, it.monthValue, it.dayOfMonth) } ?: u.day, Modifier.weight(1f), style = DshType.xs13, color = c.labelSecondary)
                    val hit = cacheHitRate(u.cachedTokens, u.inputTokens)?.let { " · " + stringResource(R.string.usage_cache_hit_short, Fmt.percent(it)) }.orEmpty()
                    Text("${Fmt.tokens(u.inputTokens + u.outputTokens)} tok$hit", style = DshType.mono12, color = c.labelTertiary) }
                Box(Modifier.padding(top = 4.dp).fillMaxWidth().height(4.dp).clip(CircleShape).background(c.borderL2)) {
                    Box(Modifier.fillMaxWidth((u.inputTokens + u.outputTokens).toFloat() / max).height(4.dp).clip(CircleShape).background(c.kindMessages))
                }
            }
            if (i < usage.lastIndex) io.github.jackwener.dsh.core.designsystem.HDivider()
        }
    }
}

@Composable
private fun Stat(label: String, value: String) = Column {
    Text(value, style = DshType.l20, color = Dsh.colors.labelPrimary)
    Text(label, style = DshType.xxs12, color = Dsh.colors.labelTertiary)
}

/** 权限与授权 tab（引擎页，v0.3 迁入）：先给总量与待办，只展开需要用户操作的权限；已授予清单、存储访问各自成子页。
 *  所有权限行共用 [PermissionRows]，避免两处重复授权逻辑；不改任何审批/授权行为。 */
@Composable
private fun PermissionsTab(vm: SettingsViewModel, open: (Route) -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    val zh = isZh()
    var bump by remember { mutableStateOf(0) }
    val tick = resumeTick() + bump
    val available = remember(tick) { PermissionCatalog.all.filter { it.available(context) } }
    val granted = available.filter { remember(tick) { it.check(context) } }
    val pending = available - granted.toSet()
    Text(stringResource(R.string.set_phone_desc), Modifier.padding(start = 4.dp, bottom = 8.dp), style = DshType.xs13, color = c.labelTertiary)
    SettingsCard {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tag(stringResource(R.string.granted) + " ${granted.size}/${available.size}", Tone.Success)
            if (pending.isNotEmpty()) Tag(stringResource(R.string.control_not_ready) + " ${pending.size}", Tone.Warn)
        }
    }
    if (pending.isNotEmpty()) {
        SettingsGroupTitle(stringResource(R.string.go_grant))
        SettingsCard { PermissionRows(pending, tick, onChanged = { bump++ }) }
    }
    Text(stringResource(R.string.restricted_hint), Modifier.padding(start = 4.dp, top = 8.dp), style = DshType.xxs12, color = c.labelTertiary)
    SettingsGroupTitle(stringResource(R.string.set_more))
    SettingsCard {
        SettingsRow(stringResource(R.string.granted), stringResource(R.string.set_phone_desc), divider = true,
            onClick = { open(io.github.jackwener.dsh.nav.GrantedPermissionsRoute) },
            trailing = { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Tag("${granted.size}", Tone.Neutral)
                DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary)
            } })
        SettingsRow(stringResource(R.string.set_storage_access), stringResource(R.string.set_storage_access_desc), divider = true,
            onClick = { open(io.github.jackwener.dsh.nav.StorageAccessRoute) },
            trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
        val kind = remember { RomKeepAlive.kinds(KeepAliveLauncher.rom.vendor).first() }
        SettingsRow(stringResource(R.string.keep_alive), keepAliveHint(kind, zh), divider = false, onClick = { KeepAliveLauncher.open(context, kind) },
            trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
    }
}

/** S-3: one-screen capability matrix — granted permissions, what they read, last use, and one-tap tightening. */
@Composable
fun PermissionsScreen(grantedOnly: Boolean, onBack: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val tick = resumeTick()
    val items = remember(tick) { PermissionCatalog.all.filter { it.available(context) && it.check(context) == grantedOnly } }
    val audit by vm.audit.collectAsStateWithLifecycle()
    val s by vm.settings.collectAsStateWithLifecycle()
    val now = System.currentTimeMillis()
    var confirmTighten by remember { mutableStateOf(false) }
    SettingsPage(stringResource(if (grantedOnly) R.string.granted else R.string.go_grant), onBack) {
        Text(stringResource(R.string.set_phone_desc), Modifier.padding(start = 4.dp), style = DshType.xs13, color = Dsh.colors.labelTertiary)
        if (grantedOnly) {
            SettingsCard {
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Tag(stringResource(PresetUi.label(s.defaultPreset)), Tone.Neutral)
                    if (s.defaultPreset != PermissionPreset.Ask && s.defaultPreset != PermissionPreset.ReadOnly) {
                        DButton(stringResource(R.string.perm_tighten), { confirmTighten = true },
                            variant = BtnVariant.Outline, size = BtnSize.Sm)
                    }
                }
            }
        }
        SettingsCard { PermissionRows(items, tick, audit = audit, now = now) }
        if (confirmTighten) io.github.jackwener.dsh.core.designsystem.DDialog(
            onDismiss = { confirmTighten = false },
            title = stringResource(R.string.perm_tighten_title),
            buttons = {
                DButton(stringResource(R.string.cancel), { confirmTighten = false }, variant = BtnVariant.Outline)
                DButton(stringResource(R.string.perm_tighten), {
                    vm.setDefaultPreset(PermissionPreset.Ask)
                    confirmTighten = false
                })
            },
        ) { Text(stringResource(R.string.perm_tighten_body), style = DshType.s14, color = Dsh.colors.labelSecondary) }
    }
}

@Composable
fun StorageAccessScreen(onBack: () -> Unit) = SettingsPage(stringResource(R.string.set_storage_access), onBack) {
    StorageAccessCard()
}

/** Shared permission rows: runtime grant + "don't ask again" fallback to system settings. */
@Composable
private fun PermissionRows(
    items: List<PermissionItem>,
    tick: Int,
    onChanged: (() -> Unit)? = null,
    audit: List<io.github.jackwener.dsh.core.session.AuditEntry> = emptyList(),
    now: Long = 0L,
) {
    val c = Dsh.colors
    val context = LocalContext.current
    val zh = isZh()
    // Runtime permissions denied with "don't ask again": 去授权 opens the app's settings page instead.
    var requested by remember { mutableStateOf<String?>(null) }
    var blocked by rememberSaveable { mutableStateOf(setOf<String>()) }
    val runtime = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        val id = requested
        if (id != null && res.values.none { it } && PermissionCatalog.permanentlyDenied(context, res.keys)) blocked = blocked + id
        onChanged?.invoke()
    }
    if (items.isEmpty()) {
        SettingsRow(stringResource(R.string.control_ready), null, divider = false,
            leading = { StateDot(DotKind.Done) })
        return
    }
    items.forEachIndexed { i, p ->
        val granted = remember(tick) { p.check(context) }
        val used = PermissionUsage.age(now, PermissionUsage.lastUsed(audit, p.id))
        val usedText = when (used?.second) {
            "now" -> stringResource(R.string.perm_used_now)
            "min" -> stringResource(R.string.perm_used_min, used.first)
            "hour" -> stringResource(R.string.perm_used_hour, used.first)
            "day" -> stringResource(R.string.perm_used_day, used.first)
            else -> null
        }
        val subtitle = listOfNotNull(p.why(zh), usedText?.let { stringResource(R.string.perm_used_suffix, it) }).joinToString(" · ")
        SettingsRow(p.title(zh), subtitle, divider = i > 0,
            leading = { StateDot(if (granted) DotKind.Done else DotKind.Idle) },
            trailing = {
                if (granted) Tag(stringResource(R.string.granted), Tone.Success)
                else DButton(stringResource(if (p.id in blocked) R.string.open_system_settings else R.string.go_grant), {
                    val rt = p.runtime
                    if (rt != null && p.id !in blocked) { requested = p.id; runtime.launch(rt.toTypedArray()) }
                    else if (rt != null) runCatching { context.startActivity(PermissionCatalog.appDetails(context).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    else runCatching { context.startActivity((p.intent(context) ?: PermissionCatalog.appDetails(context)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }, variant = BtnVariant.Outline, size = BtnSize.Sm)
            })
    }
}

/**
 * 手机操控: the channel preference and live status. It is a preference only — every channel still
 * goes through the same approvals, privacy gate, focus check and untrusted marking; selecting an
 * explicit channel never falls back to a different channel.
 */
@Composable
private fun ControlSection(vm: SettingsViewModel, open: (Route) -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    val s by vm.settings.collectAsStateWithLifecycle()
    val mode = s.controlMode
    val (_, shizuku) = rememberShellState()
    val adb = remember { localAdbOf(context) }
    val adbState by adb.state.collectAsStateWithLifecycle()
    val tick = resumeTick()
    val a11yOn = remember(tick) { PermissionCatalog.byId("accessibility")?.check(context) == true }
    Text(stringResource(R.string.control_desc), Modifier.padding(start = 4.dp, top = 12.dp, bottom = 8.dp), style = DshType.xs13, color = c.labelTertiary)
    SettingsCard {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(R.string.control_mode), style = DshType.xs13m, color = c.labelTertiary)
            Segmented(
                io.github.jackwener.dsh.core.platform.ControlMode.entries.map { stringResource(controlLabel(it)) },
                io.github.jackwener.dsh.core.platform.ControlMode.entries.indexOf(mode),
                { vm.setControlMode(io.github.jackwener.dsh.core.platform.ControlMode.entries[it]) },
            )
            Text(stringResource(controlHint(mode)), style = DshType.xs13, color = c.labelSecondary)
        }
    }
    SettingsGroupTitle(stringResource(R.string.control_current))
    SettingsCard {
        val shellLabel = when (mode) {
            io.github.jackwener.dsh.core.platform.ControlMode.Shizuku -> "Shizuku"
            io.github.jackwener.dsh.core.platform.ControlMode.Adb -> "ADB"
            io.github.jackwener.dsh.core.platform.ControlMode.Accessibility -> stringResource(R.string.control_none)
            io.github.jackwener.dsh.core.platform.ControlMode.Auto ->
                if (shizuku.ready) "Shizuku" else if (adbState.ready) "ADB" else stringResource(R.string.control_not_ready)
        }
        val shellReady = when (mode) {
            io.github.jackwener.dsh.core.platform.ControlMode.Shizuku -> shizuku.ready
            io.github.jackwener.dsh.core.platform.ControlMode.Adb -> adbState.ready
            io.github.jackwener.dsh.core.platform.ControlMode.Accessibility -> false
            io.github.jackwener.dsh.core.platform.ControlMode.Auto -> shizuku.ready || adbState.ready
        }
        val shell = when {
            mode == io.github.jackwener.dsh.core.platform.ControlMode.Accessibility -> shellLabel
            mode == io.github.jackwener.dsh.core.platform.ControlMode.Auto && !shellReady -> stringResource(R.string.control_not_ready)
            else -> "$shellLabel · ${stringResource(if (shellReady) R.string.control_ready else R.string.control_not_ready)}"
        }
        val structureReady = when (mode) {
            io.github.jackwener.dsh.core.platform.ControlMode.Accessibility -> a11yOn
            io.github.jackwener.dsh.core.platform.ControlMode.Shizuku,
            io.github.jackwener.dsh.core.platform.ControlMode.Adb -> shellReady
            io.github.jackwener.dsh.core.platform.ControlMode.Auto -> a11yOn || shellReady
        }
        SettingsRow(stringResource(R.string.control_channel_shell), shell,
            divider = false, leading = { StateDot(if (shellReady) DotKind.Done else DotKind.Idle) },
            trailing = { Tag(stringResource(if (shellReady) R.string.control_ready else R.string.control_not_ready), if (shellReady) Tone.Success else Tone.Neutral) })
        SettingsRow(stringResource(R.string.control_channel_structure),
            stringResource(when (mode) {
                io.github.jackwener.dsh.core.platform.ControlMode.Accessibility -> R.string.control_structure_a11y
                io.github.jackwener.dsh.core.platform.ControlMode.Shizuku,
                io.github.jackwener.dsh.core.platform.ControlMode.Adb -> R.string.control_structure_shell
                io.github.jackwener.dsh.core.platform.ControlMode.Auto -> R.string.control_structure_auto
            }),
            leading = { StateDot(if (structureReady) DotKind.Done else DotKind.Idle) },
            trailing = { Tag(stringResource(if (structureReady) R.string.control_ready else R.string.control_not_ready), if (structureReady) Tone.Success else Tone.Neutral) })
        SettingsRow(stringResource(R.string.control_channel_background),
            stringResource(when {
                !mode.backgroundScreen -> R.string.control_background_needs_shizuku
                !s.agentScreen -> R.string.control_background_off
                else -> R.string.control_background_on
            }),)
    }
    // Channel configuration lives on its own page: the overview stays a glanceable status board.
    SettingsGroupTitle(stringResource(R.string.set_more))
    SettingsCard {
        SettingsRow(stringResource(R.string.shz_group), null, divider = true,
            onClick = { open(io.github.jackwener.dsh.nav.ShellGuideRoute) },
            trailing = { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Tag(stringResource(if (shizuku.ready) R.string.control_ready else R.string.control_not_ready), if (shizuku.ready) Tone.Success else Tone.Neutral)
                DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary)
            } })
        SettingsRow(stringResource(R.string.adb_card_title), null, divider = true,
            onClick = { open(io.github.jackwener.dsh.nav.LocalAdbRoute) },
            trailing = { Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Tag(localAdbStateLabel(context, adbState), when (adbState) { is LocalAdbState.Ready -> Tone.Success; is LocalAdbState.Unreachable -> Tone.Warn; else -> Tone.Neutral })
                DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary)
            } })
        SettingsRow(stringResource(R.string.control_background), stringResource(R.string.agent_screen_setting_desc), divider = false,
            onClick = { open(io.github.jackwener.dsh.nav.AgentScreenRoute) },
            trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
    }
}

/** 手机操控 → one channel's configuration (Shizuku / ADB / background screen). */
enum class ChannelGuide { Shizuku, Adb, Background }

@Composable
fun ChannelGuideScreen(kind: ChannelGuide, onBack: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val s by vm.settings.collectAsStateWithLifecycle()
    when (kind) {
        ChannelGuide.Shizuku -> SettingsPage(stringResource(R.string.shz_group), onBack) { ShellAccessCard() }
        ChannelGuide.Adb -> SettingsPage(stringResource(R.string.adb_card_title), onBack) { LocalAdbCard() }
        ChannelGuide.Background -> SettingsPage(stringResource(R.string.control_background), onBack) {
            val mode = s.controlMode
            val degraded = remember { vm.agentScreenDegraded }
            SettingsCard {
                SettingsRow(stringResource(R.string.agent_screen_setting), stringResource(R.string.agent_screen_setting_desc) +
                    (if (degraded) "\n" + stringResource(R.string.agent_screen_setting_desc_degraded) else ""), divider = false,
                    trailing = { DSwitch(s.agentScreen && mode.backgroundScreen, vm::setAgentScreen, enabled = mode.backgroundScreen) })
            }
        }
    }
}

private fun controlLabel(mode: io.github.jackwener.dsh.core.platform.ControlMode) = when (mode) {
    io.github.jackwener.dsh.core.platform.ControlMode.Auto -> R.string.control_auto
    io.github.jackwener.dsh.core.platform.ControlMode.Shizuku -> R.string.control_shizuku
    io.github.jackwener.dsh.core.platform.ControlMode.Adb -> R.string.control_adb
    io.github.jackwener.dsh.core.platform.ControlMode.Accessibility -> R.string.control_accessibility
}

private fun controlHint(mode: io.github.jackwener.dsh.core.platform.ControlMode) = when (mode) {
    io.github.jackwener.dsh.core.platform.ControlMode.Auto -> R.string.control_auto_desc
    io.github.jackwener.dsh.core.platform.ControlMode.Shizuku -> R.string.control_shizuku_desc
    io.github.jackwener.dsh.core.platform.ControlMode.Adb -> R.string.control_adb_desc
    io.github.jackwener.dsh.core.platform.ControlMode.Accessibility -> R.string.control_accessibility_desc
}

@Composable
private fun AboutSection(vm: SettingsViewModel, open: (Route) -> Unit) {
    val c = Dsh.colors
    SettingsCard {
        SettingsRow("DSH", stringResource(R.string.version, BuildConfig.VERSION_NAME), divider = false,
            leading = { io.github.jackwener.dsh.core.designsystem.Whale(width = 22.dp) })
        val s by vm.settings.collectAsStateWithLifecycle()
        io.github.jackwener.dsh.feature.update.UpdateSettingsRows(vm.updater, s.autoUpdateCheck, { vm.setAutoUpdateCheck(it) })
        SettingsRow(stringResource(R.string.about_disclaimer_title), stringResource(R.string.about_disclaimer), divider = true)
        // Attribution for the bundled official Shizuku APK (Apache-2.0); tap shows the license shipped with it.
        val shizukuLicense = remember { runCatching { vm.context.assets.open("shizuku/LICENSE").bufferedReader().use { it.readText() } }.getOrNull() }
        var showLicense by remember { mutableStateOf(false) }
        if (shizukuLicense != null) SettingsRow(stringResource(R.string.about_oss_title),
            stringResource(R.string.about_oss_shizuku, io.github.jackwener.dsh.BuildConfig.SHIZUKU_VERSION), divider = true,
            onClick = { showLicense = !showLicense },
            trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
        if (showLicense && shizukuLicense != null) Box(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
            CodeCard(shizukuLicense, label = "Shizuku · LICENSE (Apache-2.0)", maxHeight = 320.dp)
        }
    }
}

/** The engine page opens the engine tab unless a deep link asked for the permissions tab (v0.3). */
internal fun engineTabIndex(tab: String?): Int = if (tab == EngineTabs.PERMISSIONS) 1 else 0

/** 引擎与权限：引擎 tab（状态与控制、自检与诊断、常驻保活、运行参数和日志）+ 权限与授权 tab，独立成页，不进设置索引。 */
@Composable
fun EngineScreen(onBack: () -> Unit, open: (Route) -> Unit, tab: String? = null, vm: SettingsViewModel = hiltViewModel()) {
    var selected by rememberSaveable { mutableStateOf(engineTabIndex(tab)) }
    // Keep the saved tab across rotation (tab == appliedTab ⇒ no reset), but follow the route when
    // the destination is reused with a new initial tab (B01-R1 P2-3).
    var appliedTab by rememberSaveable { mutableStateOf(tab) }
    LaunchedEffect(tab) { if (tab != appliedTab) { appliedTab = tab; selected = engineTabIndex(tab) } }
    SettingsPage(stringResource(R.string.engine_and_perms), onBack) {
        Segmented(listOf(stringResource(R.string.engine_tab_engine), stringResource(R.string.engine_tab_permissions)),
            selected, { selected = it }, modifier = Modifier.fillMaxWidth())
        if (selected == 0) EngineBody(vm) else PermissionsTab(vm, open)
    }
}

@Composable
private fun EngineBody(vm: SettingsViewModel) {
    val c = Dsh.colors
    val engine by vm.engineState.collectAsStateWithLifecycle()
    val s by vm.settings.collectAsStateWithLifecycle()
    val checks by vm.doctor.collectAsStateWithLifecycle()
    val report by vm.diagnostics.collectAsStateWithLifecycle()
    val ext: io.github.jackwener.dsh.feature.extensions.ExtensionsViewModel = hiltViewModel()
    var storageUsage by remember { mutableStateOf<StorageUsageReader.Report?>(null) }
    LaunchedEffect(Unit) { storageUsage = withContext(Dispatchers.IO) { StorageUsageReader.measure(vm.context) } }
    LaunchedEffect(Unit) { vm.runDoctor() }
    // v0.3: the page shell (title + tabs) lives in EngineScreen; this is the 引擎 tab body only.
        SettingsCard {
            SettingsRow(stringResource(R.string.engine_section_status), when (val e = engine) {
                EngineState.Ready -> stringResource(R.string.engine_ready)
                EngineState.Starting -> stringResource(R.string.starting_engine)
                EngineState.Stopped -> stringResource(R.string.engine_idle)
                is EngineState.Failed -> e.message.take(300)
            }, divider = false, stacked = true,
                leading = { StateDot(when (engine) { EngineState.Ready -> DotKind.Done; is EngineState.Failed -> DotKind.Error; else -> DotKind.Idle }) }) {
                Row(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (engine is EngineState.Ready) DButton(stringResource(R.string.engine_stop), { vm.stopEngine() }, variant = BtnVariant.Outline, size = BtnSize.Sm)
                    else DButton(stringResource(R.string.engine_start), { vm.startEngine() }, size = BtnSize.Sm)
                    DButton(stringResource(R.string.restart_engine), { vm.restartEngine(); vm.runDoctor() }, variant = BtnVariant.Outline, size = BtnSize.Sm,
                        icon = R.drawable.dsw_refresh_outline)
                }
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    vm.engineVersion?.let { Tag("DeepSeek Harness $it", Tone.Neutral) }
                    if (s.engineKeepAlive) Tag(stringResource(R.string.engine_keep_alive), Tone.Success)
                    if (s.engineCompatOn) Tag(stringResource(R.string.engine_compat_tag), Tone.Info)
                }
                Text(stringResource(R.string.engine_page_desc), Modifier.padding(top = 8.dp), style = DshType.xs13, color = c.labelTertiary)
            }
            SettingsRow(stringResource(R.string.ext_safe_mode_start), stringResource(R.string.ext_safe_mode_start_desc), stacked = true) {
                DButton(stringResource(R.string.ext_safe_mode_start), { ext.startSafeMode(); vm.runDoctor() }, variant = BtnVariant.Outline, size = BtnSize.Sm)
            }
        }
        SettingsGroupTitle(stringResource(R.string.doctor))
        SettingsCard {
            checks.forEachIndexed { i, ch ->
                SettingsRow(ch.title, ch.detail, divider = i > 0,
                    leading = { StateDot(when (ch.ok) { true -> DotKind.Done; false -> DotKind.Error; null -> DotKind.Idle }) },
                    trailing = { Tag(if (ch.ok == true) stringResource(R.string.control_ready) else if (ch.ok == false) stringResource(R.string.control_not_ready) else "—",
                        when (ch.ok) { true -> Tone.Success; false -> Tone.Error; null -> Tone.Neutral }) },
                    onClick = ch.fix?.let { f -> { runCatching { vm.context.startActivity(f.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } } })
            }
            Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.CenterEnd) {
                DButton(stringResource(R.string.doctor_rerun), { vm.runDoctor() }, variant = BtnVariant.Outline, size = BtnSize.Sm, icon = R.drawable.dsw_refresh_outline)
            }
        }
        SettingsCard {
            SettingsRow(stringResource(R.string.diag_entry), stringResource(R.string.diag_entry_desc), divider = false,
                onClick = { vm.openDiagnostics() },
                trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
        }
        report?.let { DiagnosticsSheet(it, vm::closeDiagnostics) }
        SettingsGroupTitle(stringResource(R.string.storage_usage_title))
        SettingsCard {
            val usage = storageUsage
            if (usage == null) {
                SettingsRow(stringResource(R.string.storage_usage_measuring), divider = false)
            } else {
                SettingsRow(stringResource(R.string.storage_usage_total), Fmt.bytes(usage.totalBytes), divider = true)
                usage.rows.forEachIndexed { i, row ->
                    SettingsRow(stringResource(storageLabel(row.key)), Fmt.bytes(row.bytes), divider = i < usage.rows.lastIndex)
                }
                Text(stringResource(R.string.storage_usage_desc), Modifier.padding(horizontal = 16.dp, vertical = 10.dp), style = DshType.xxs12, color = c.labelTertiary)
            }
        }
        SettingsGroupTitle(stringResource(R.string.engine_keep_alive_section))
        KeepAliveCard(vm)
        SettingsGroupTitle(stringResource(R.string.set_engine_options))
        SettingsCard { EngineOptionRows(vm) }
        vm.engineLog?.let { log ->
            SettingsGroupTitle(stringResource(R.string.engine_log))
            CodeCard(log, label = "engine.log", maxHeight = 320.dp)
        }
        vm.lastEngineExit?.let { record ->
            SettingsGroupTitle(stringResource(R.string.engine_last_exit))
            CodeCard(record, label = "exit / tombstone", maxHeight = 320.dp)
        }
}

private fun storageLabel(key: String): Int = when (key) {
    "engine" -> R.string.storage_usage_engine
    "workspace" -> R.string.storage_usage_workspace
    "engine_home" -> R.string.storage_usage_engine_home
    "logs" -> R.string.storage_usage_logs
    "shots" -> R.string.storage_usage_shots
    "cache" -> R.string.storage_usage_cache
    else -> R.string.storage_usage_database
}

/**
 * 兼容模式 (no JS JIT code, on by itself after repeated native crashes) and 引擎启动参数 (#66), an
 * advanced field behind a row: the options are checked as typed and a refused one is named.
 * Both apply when the engine next starts (an idle engine restarts for them).
 */
@Composable
private fun EngineOptionRows(vm: SettingsViewModel) {
    val c = Dsh.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    val auto = s.engineCompat == null && s.engineCompatAutoAt > 0
    val desc = stringResource(R.string.engine_compat_desc) + if (auto) "\n" + stringResource(R.string.engine_compat_auto,
        java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(s.engineCompatAutoAt))) else ""
    SettingsRow(stringResource(R.string.engine_compat), desc, divider = false, trailing = { DSwitch(s.engineCompatOn, { vm.setEngineCompat(it) }) })
    var open by rememberSaveable { mutableStateOf(s.engineNodeOptions.isNotEmpty()) }
    SettingsRow(stringResource(R.string.set_engine_options), s.engineNodeOptions.ifEmpty { stringResource(R.string.set_engine_options_none) },
        onClick = { open = !open }, trailing = { DIcon(if (open) R.drawable.dsw_chevron_up_outline else R.drawable.dsw_chevron_down_outline, size = 14.dp, tint = c.labelTertiary) })
    if (open) Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        var text by remember(s.engineNodeOptions) { mutableStateOf(s.engineNodeOptions) }
        val rejected = EngineRuntimeEnv.rejectedNodeOptions(text)
        Text(stringResource(R.string.set_engine_options_desc), style = DshType.xxs12, color = c.labelTertiary)
        DInput(text, { text = it }, placeholder = "--max-old-space-size=1024")
        if (rejected.isNotEmpty()) Text(stringResource(R.string.set_engine_options_refused, rejected.joinToString(" ")), style = DshType.xxs12, color = c.error)
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            DButton(stringResource(R.string.save), { vm.setEngineNodeOptions(text) }, size = BtnSize.Sm,
                enabled = rejected.isEmpty() && text.trim() != s.engineNodeOptions)
        }
    }
}

/** 引擎常驻, then vendor keep-alive: detected ROM, recents-lock tip and one button per setting worth changing. */
@Composable
private fun KeepAliveCard(vm: SettingsViewModel) {
    val c = Dsh.colors
    val context = LocalContext.current
    val zh = isZh()
    val tick = resumeTick()
    val rom = KeepAliveLauncher.rom
    val s by vm.settings.collectAsStateWithLifecycle()
    SettingsCard {
        SettingsRow(stringResource(R.string.engine_keep_alive), stringResource(R.string.engine_keep_alive_desc), divider = false,
            trailing = { DSwitch(s.engineKeepAlive, vm::setEngineKeepAlive) })
        SettingsRow(stringResource(R.string.keep_alive_device, rom.label(zh)),
            stringResource(R.string.keep_alive_desc) + "\n" + RomKeepAlive.recentsHint(rom.vendor).text(zh))
        RomKeepAlive.kinds(rom.vendor).forEach { kind ->
            // Re-read on every resume so coming back from system settings updates the battery row.
            val status = remember(tick, kind) { KeepAliveLauncher.status(context, kind) }
            val statusText = stringResource(when (status) {
                RomKeepAlive.RowStatus.Exempt -> R.string.keep_alive_exempt
                RomKeepAlive.RowStatus.NotExempt -> R.string.keep_alive_not_exempt
                RomKeepAlive.RowStatus.Unreadable -> R.string.keep_alive_unreadable
                RomKeepAlive.RowStatus.ManualCheck -> R.string.keep_alive_manual_check
            })
            // Vendor switches can't be read, so those rows get no dot: a grey dot read as "off". State is always spelled out in text.
            val dot = when (status) {
                RomKeepAlive.RowStatus.Exempt -> DotKind.Done
                RomKeepAlive.RowStatus.NotExempt -> DotKind.Error
                RomKeepAlive.RowStatus.Unreadable -> DotKind.Warn
                RomKeepAlive.RowStatus.ManualCheck -> null
            }
            SettingsRow(stringResource(when (kind) {
                RomKeepAlive.Kind.AutoStart -> R.string.keep_alive_autostart
                RomKeepAlive.Kind.Background -> R.string.keep_alive_background
                RomKeepAlive.Kind.Battery -> R.string.keep_alive_battery
            }), keepAliveHint(kind, zh) + if (status == RomKeepAlive.RowStatus.Exempt) "" else "\n" + statusText,
                leading = if (dot == null) null else ({ StateDot(dot) }),
                trailing = {
                    if (status == RomKeepAlive.RowStatus.Exempt) Text(statusText, style = DshType.xs13, color = c.labelTertiary)
                    else DButton(stringResource(R.string.keep_alive_open), { KeepAliveLauncher.open(context, kind) }, variant = BtnVariant.Outline, size = BtnSize.Sm)
                })
        }
    }
}

/** The vendor hint, prefixed with "App info" when no vendor screen resolves and App info is what opens. */
@Composable
private fun keepAliveHint(kind: RomKeepAlive.Kind, zh: Boolean): String {
    val context = LocalContext.current
    val vendor = KeepAliveLauncher.rom.vendor
    val hint = RomKeepAlive.hint(vendor, kind).text(zh)
    val direct = remember(kind) { kind == RomKeepAlive.Kind.Battery || KeepAliveLauncher.hasVendorScreen(context, kind) }
    return if (direct || RomKeepAlive.targets(vendor, kind).firstOrNull() == RomKeepAlive.APP_DETAILS) hint
    else stringResource(R.string.keep_alive_via_app_info, hint)
}

/** 隐私与访问: one entry for screen privacy, notification scope and app experience. */
@Composable
private fun PrivacySection(open: (io.github.jackwener.dsh.nav.Route) -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val c = Dsh.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    var modelMenu by remember { mutableStateOf(false) }
    SettingsCard {
        SettingsRow(stringResource(R.string.dual_llm_isolation), stringResource(R.string.dual_llm_isolation_desc), divider = false, stacked = true)
        val modes = io.github.jackwener.dsh.core.capability.QuarantinePolicy.Mode.entries
        val modeLabels = listOf(R.string.isolation_off, R.string.isolation_lenient, R.string.isolation_standard, R.string.isolation_strict)
        Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)) {
            Segmented(modeLabels.map { stringResource(it) }, modes.indexOf(s.isolationMode),
                { vm.setIsolationMode(modes[it]) }, modifier = Modifier.fillMaxWidth())
        }
        if (s.isolationMode != io.github.jackwener.dsh.core.capability.QuarantinePolicy.Mode.OFF) {
            val qProvider = s.quarantineProvider
            val qModel = s.quarantineModel
            val qRoute = if (qProvider == null || qModel == null) "" else qProvider
            val qLabel = when {
                qProvider == null || qModel == null -> stringResource(R.string.quarantine_model_default)
                qProvider.isEmpty() -> DEEPSEEK_MODELS.firstOrNull { it.first == qModel }?.second ?: qModel
                else -> s.providers.firstOrNull { it.id == qProvider }?.let { "$qModel · ${it.name}" }
                    ?: s.engineCatalog.provider(qProvider)?.let { "${it.model(qModel)?.label ?: qModel} · ${it.label}" }
                    ?: qModel
            }
            Box {
                SettingsRow(stringResource(R.string.quarantine_model), qLabel, divider = true, onClick = { modelMenu = true },
                    trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
                DMenu(modelMenu, { modelMenu = false }) {
                    val sources = io.github.jackwener.dsh.core.provider.ModelSources.build(s.providers, s.engineCatalog.providers)
                    var qSource by remember(modelMenu) {
                        mutableStateOf(if (qProvider == null || qProvider.isEmpty()) io.github.jackwener.dsh.core.provider.ModelSources.DEEPSEEK else qProvider)
                    }
                    val active = sources.firstOrNull { it.id == qSource } ?: sources.first()
                    MenuItem(stringResource(R.string.quarantine_model_default), { modelMenu = false; vm.setQuarantineModel(null, null) },
                        selected = qProvider == null)
                    ModelSourceTabs(sources.map { it.id to it.label }, active.id, onSelect = { qSource = it })
                    active.models.forEach { m ->
                        MenuItem(m.label, { modelMenu = false; vm.setQuarantineModel(if (m.isDeepSeek) "" else m.routeProvider, m.id) },
                            description = m.description,
                            selected = ModelSources.isSelected(m, qProvider, qModel))
                    }
                }
            }
            val levels = when {
                qRoute.isEmpty() -> emptyList()
                qProvider == "" || qProvider == null -> emptyList()
                else -> {
                    val p = s.providers.firstOrNull { it.id == qProvider }
                    (if (p != null) ReasoningLevels.of(p, qModel!!, s.reasoningCatalog)
                    else ReasoningLevels.of(qProvider, qModel!!, s.reasoningCatalog))?.levels.orEmpty()
                }
            }
            if (levels.isNotEmpty()) SettingsRow(stringResource(R.string.quarantine_effort), stringResource(R.string.quarantine_effort_desc), divider = true, stacked = true) {
                val chosen = s.quarantineEffort
                Segmented(listOf(stringResource(R.string.quarantine_effort_lowest)) + levels.map { it.name },
                    if (chosen == null) 0 else levels.indexOfFirst { it.id == chosen } + 1,
                    { i -> vm.setQuarantineEffort(if (i == 0) null else levels[i - 1].id) })
            }
        }
    }
    SettingsCard {
        SettingsRow(stringResource(R.string.privacy_per_app), stringResource(R.string.privacy_per_app_desc),
            divider = false, onClick = { open(io.github.jackwener.dsh.nav.AppPrivacyListRoute) },
            trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
    }
    // B07 主动建议（只读陪伴）: one switch + the restore row for 「不再提示」的 apps (§6).
    SettingsCard {
        SettingsRow(stringResource(R.string.settings_proactive), stringResource(R.string.settings_proactive_desc),
            divider = s.proactiveNever.isNotEmpty(), onClick = { vm.setProactive(!s.proactiveEnabled) }) {
            DSwitch(s.proactiveEnabled, vm::setProactive)
        }
        if (s.proactiveNever.isNotEmpty()) {
            SettingsRow(stringResource(R.string.proactive_recover, s.proactiveNever.size),
                divider = false, onClick = { vm.restoreProactiveNever() })
        }
    }
    SettingsCard {
        SettingsRow(stringResource(R.string.im_connectors), stringResource(R.string.im_connectors_desc),
            divider = false, onClick = { open(io.github.jackwener.dsh.nav.McpRoute()) },
            trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
    }
    SecurityChangeLogRow(vm)
    GlobalRedactionRules(vm)
}

/**
 * First run without a credential (dsh onboarding's model step): whale + 探索未至之境, then the
 * choice — 登录 DeepSeek 账号 (primary; the sign-in dialog and the in-app sign-in screen take over) or 使用 API
 * Key (the key card). Straight into the conversation once either exists.
 */
@Composable
fun Onboarding(showKey: Boolean, onShowKey: (Boolean) -> Unit, onDone: () -> Unit, onThirdParty: () -> Unit = {}, onSkip: () -> Unit = {}, vm: SettingsViewModel = hiltViewModel()) {
    val c = Dsh.colors
    val scope = rememberCoroutineScope()
    val status by vm.keyStatus.collectAsStateWithLifecycle()
    val account = vm.account
    val accountState by account.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    var key by remember { mutableStateOf("") }
    LaunchedEffect(accountState.signedIn) { if (accountState.signedIn) onDone() }
    Column(Modifier.fillMaxSize().dshBackground().statusBarsPadding().navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(48.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            io.github.jackwener.dsh.core.designsystem.Whale(width = 34.dp)
            Spacer(Modifier.width(10.dp))
            Text(stringResource(R.string.hero_title), style = DshType.xl24.copy(fontWeight = androidx.compose.ui.text.font.FontWeight(500)), color = c.labelPrimary)
        }
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.onb_tagline), style = DshType.s14, color = c.labelTertiary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
        Spacer(Modifier.height(32.dp))
        SettingsCard {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(stringResource(R.string.acct_login_title), style = DshType.base16m, color = c.labelPrimary)
                Text(stringResource(R.string.acct_login_desc), style = DshType.xs13, color = c.labelTertiary)
                DButton(stringResource(R.string.onb_sign_in), { account.startSignIn() }, Modifier.fillMaxWidth(), size = BtnSize.Lg,
                    enabled = !accountState.active)
                DButton(stringResource(R.string.onb_use_key), { onShowKey(!showKey) }, Modifier.fillMaxWidth(), variant = BtnVariant.Outline, size = BtnSize.Lg)
                if (showKey) {
                    HDividerSpaced()
                    Text(stringResource(R.string.onb_key_body), style = DshType.xs13, color = c.labelTertiary)
                    DInput(key, { key = it }, placeholder = "sk-…", secret = true, keyboardType = KeyboardType.Password)
                    when (status) {
                        null -> {}
                        "checking" -> Text(stringResource(R.string.key_checking), style = DshType.xxs12, color = c.labelTertiary)
                        else -> Text(stringResource(R.string.key_invalid, status!!), style = DshType.xxs12, color = c.error)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(stringResource(R.string.key_get), Modifier.weight(1f).clip(Radius.sm).clickable { openKeyPage(context) }.padding(vertical = 6.dp),
                            style = DshType.xs13, color = c.link)
                        DButton(stringResource(R.string.continue_), { scope.launch { if (vm.saveKey(key) == null) onDone() } }, enabled = key.isNotBlank() && status != "checking")
                    }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Text(stringResource(R.string.onb_third_party), Modifier.clip(Radius.sm).clickable(onClick = onThirdParty).padding(8.dp), style = DshType.xs13, color = c.link)
        Spacer(Modifier.height(4.dp))
        // 跳过/稍后再选: persist the choice so later launches go straight to home (no credential faked).
        DButton(stringResource(R.string.skip), { scope.launch { vm.skipOnboarding(); onSkip() } }, Modifier.fillMaxWidth(), variant = BtnVariant.Ghost, size = BtnSize.Sm)
        Spacer(Modifier.height(4.dp))
        Text(stringResource(R.string.onb_disclaimer), style = DshType.xxs12, color = c.labelTertiary, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

@Composable
private fun HDividerSpaced() = io.github.jackwener.dsh.core.designsystem.HDivider(Modifier.padding(vertical = 4.dp))
