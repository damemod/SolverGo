package io.github.jackwener.dsh.feature.conversation

import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.data.SearchHit
import io.github.jackwener.dsh.core.data.SessionEntity
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DMenu
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.EmptyNote
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.MenuDivider
import io.github.jackwener.dsh.core.designsystem.MenuItem
import io.github.jackwener.dsh.core.designsystem.MenuSectionTitle
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.Wordmark
import io.github.jackwener.dsh.core.designsystem.pressable
import io.github.jackwener.dsh.core.extensions.PanelPage
import io.github.jackwener.dsh.core.session.RowStatus
import io.github.jackwener.dsh.feature.extensions.PanelIcons
import kotlinx.coroutines.delay

private enum class ArchiveFilter { Hide, All, Only }

/**
 * Fixed (non-list) drawer chrome, counted conservatively so a window that just fits never
 * overflows when the search field (DInput 34 + padding 8 = 42) or the archive undo bar
 * (min 44 + padding 8 = 52) appears on top of the base: brand 56 + new-session 40 + sessions
 * header 40 + footer 44 + paddings 22 + search 42 + undo 52.
 */
internal const val DRAWER_FIXED_DP = 296f
/** One secondary entry row (and the collapsed 更多 row) is 40 dp tall. */
internal const val DRAWER_ENTRY_DP = 40f
/** Minimum scrollable height the session list keeps even in collapsed / short drawers (P-UX-02). */
internal const val MIN_SESSION_LIST_DP = 96f
/** Secondary entries rendered outside the panels section (plugins/overview/engine/automation/perms/privacy/settings). */
internal const val DRAWER_SECONDARY_ENTRIES = 7
/** The 面板 section title above plugin entries (line + paddings); present only when panels exist. */
internal const val DRAWER_PANEL_TITLE_DP = 30f

/**
 * Whether the drawer is too short to show every secondary entry AND still leave the session list
 * its [MIN_SESSION_LIST_DP] minimum (P-UX-02: landscape phones, split-screen slivers). The caller
 * then collapses the entries into a single 更多 row, expanded as a bounded scrollable overlay so
 * nothing is ever clipped. Pure so the threshold is test-locked — decided from the real available
 * height, never from a device name.
 */
internal fun drawerCompact(availableHeightDp: Float, secondaryEntries: Int, panelEntries: Int): Boolean =
    DRAWER_FIXED_DP + (secondaryEntries + panelEntries) * DRAWER_ENTRY_DP +
        (if (panelEntries > 0) DRAWER_PANEL_TITLE_DP else 0f) + MIN_SESSION_LIST_DP > availableHeightDp

/** dsh left sidebar as a phone drawer: brand, 新会话, 自动化任务, flat session list (last updated), account footer. */
@Composable
fun SessionDrawer(
    sessions: List<SessionEntity>,
    status: Map<String, RowStatus>,
    currentId: String,
    onNew: () -> Unit,
    /** Opens the session; [seq] is the matching event to jump to when a search hit was tapped. */
    onOpen: (String, Long?) -> Unit,
    onAutomation: () -> Unit,
    onOverview: () -> Unit = {},
    onEngine: () -> Unit = {},
    /** Plugin panels offered here (#103, entry `sidebar`), opened with [onPanel]. */
    panels: List<PanelPage> = emptyList(),
    onPanel: (String) -> Unit = {},
    /** Opens Settings, optionally at a section (SettingsSection name). */
    onSettings: (String?) -> Unit,
    onClose: () -> Unit,
    onRename: (String, String) -> Unit,
    onPin: (String, Boolean) -> Unit,
    /** 免打扰 on / off (#43). */
    onMute: (String, Boolean) -> Unit,
    onArchive: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onExport: (String) -> Unit = {},
    /** Remote mode (#51): the workspace switcher (this phone or a computer), shown above the entries. */
    workspace: @Composable () -> Unit = {},
    /** Existing working-directory picker, shown as 工作区 in the sidebar (null while a remote workspace is selected). */
    onPickWorkingDirectory: (() -> Unit)? = null,
    workingDirectoryLabel: String? = null,
    /** A1 full-text search: message-body hits grouped by session (null = not searched yet). */
    searchHits: Map<String, List<SearchHit>>? = null,
    onSearchQuery: (String) -> Unit = {},
) {
    val c = Dsh.colors
    var searching by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var filter by remember { mutableStateOf(ArchiveFilter.Hide) }
    var filterOpen by remember { mutableStateOf(false) }
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) { while (true) { delay(30_000); now = System.currentTimeMillis() } }
    val shown = sessions.filter {
        when (filter) { ArchiveFilter.Hide -> !it.archived; ArchiveFilter.All -> true; ArchiveFilter.Only -> it.archived }
    }.filter {
        query.isBlank() || it.title.contains(query, ignoreCase = true) || (searchHits != null && it.id in searchHits)
    }

    BoxWithConstraints(Modifier.fillMaxHeight().background(c.sidebar).statusBarsPadding().navigationBarsPadding().padding(horizontal = 12.dp, vertical = 6.dp)) {
        // Short heights collapse the secondary entries into one 更多 row so the session list keeps
        // its scrollable minimum (P-UX-02); tall windows keep every entry expanded as before.
        val compact = drawerCompact(maxHeight.value, DRAWER_SECONDARY_ENTRIES, panels.size)
        var moreOpen by remember { mutableStateOf(false) }
        Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().height(56.dp).padding(start = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Wordmark(Modifier.weight(1f))
            IconBtn(R.drawable.dsw_panel_left_outline, onClose, contentDescription = stringResource(R.string.collapse_sidebar))
        }
        Row(Modifier.padding(horizontal = 2.dp).padding(bottom = 10.dp).fillMaxWidth().height(40.dp).clip(Radius.md).background(c.hoverSolid).pressable(onNew, Radius.md)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DIcon(R.drawable.dsw_new_chat_outline, size = 14.dp, tint = c.labelPrimary)
            Text(stringResource(R.string.new_session), style = DshType.s14, color = c.labelPrimary)
            Box(Modifier.weight(1f)) { workspace() }
        }
        if (compact) {
            PanelEntry(R.drawable.dsw_ellipsis_outline, stringResource(R.string.drawer_more)) { moreOpen = !moreOpen }
        }
        // P-UX-02: on short heights the entries never render inline — they live in the bounded
        // scrollable overlay over the list area below, so no compact height can clip entries,
        // list or footer.
        if (!compact) SecondaryEntries(panels, onSettings, onOverview, onEngine, onAutomation, onPanel)
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).padding(start = 8.dp, top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.sessions), Modifier.weight(1f), style = DshType.xs13m, color = c.labelTertiary)
            IconBtn(R.drawable.dsw_search_outline, { searching = !searching; if (!searching) { query = ""; onSearchQuery("") } }, size = 40.dp, iconSize = 14.dp, tint = c.labelTertiary,
                contentDescription = stringResource(R.string.search_sessions))
            onPickWorkingDirectory?.let { pick ->
                IconBtn(R.drawable.dsw_folder_open_outline, pick, size = 40.dp, iconSize = 14.dp, tint = c.labelTertiary,
                    contentDescription = stringResource(R.string.remote_workdir))
            }
            Box {
                IconBtn(R.drawable.dsw_sliders_two_outline, { filterOpen = true }, size = 40.dp, iconSize = 14.dp, tint = c.labelTertiary,
                    contentDescription = stringResource(R.string.filter_sessions))
                DMenu(filterOpen, { filterOpen = false }) {
                    MenuSectionTitle(stringResource(R.string.filter_sessions))
                    MenuItem(stringResource(R.string.filter_hide_archived), { filter = ArchiveFilter.Hide; filterOpen = false }, selected = filter == ArchiveFilter.Hide)
                    MenuItem(stringResource(R.string.filter_all), { filter = ArchiveFilter.All; filterOpen = false }, selected = filter == ArchiveFilter.All)
                    MenuItem(stringResource(R.string.filter_only_archived), { filter = ArchiveFilter.Only; filterOpen = false }, selected = filter == ArchiveFilter.Only)
                }
            }
        }
        if (searching) Box(Modifier.padding(horizontal = 2.dp, vertical = 4.dp)) { DInput(query, { query = it; onSearchQuery(it) }, placeholder = stringResource(R.string.search_sessions), minHeight = 34.dp) }
        // dsh: 会话已归档，可 [撤销].
        var archived by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(archived) { if (archived != null) { delay(5000); archived = null } }
        val archive: (String, Boolean) -> Unit = { id, on -> onArchive(id, on); archived = if (on) id else null }
        val branched = remember(shown) { branchOrder(shown) }
        Box(Modifier.weight(1f).heightIn(min = MIN_SESSION_LIST_DP.dp)) {
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            if (shown.isEmpty()) item { EmptyNote(stringResource(if (query.isBlank()) R.string.no_sessions else R.string.no_matching_sessions)) }
            items(branched, key = { (s, _) -> s.id }) { (s, depth) ->
                val hits = searchHits?.get(s.id)
                Row(Modifier.padding(start = (depth * 12).dp)) {
                    if (depth > 0) Text("↳ ${io.github.jackwener.dsh.core.session.ForkKind.of(s.forkKind)?.id ?: "fork"}",
                        style = DshType.xs13, color = c.labelCaption, modifier = Modifier.padding(end = 2.dp, top = 10.dp))
                    SessionRow(s, status[s.id] ?: RowStatus.Idle, s.id == currentId, now,
                        { onOpen(s.id, hits?.firstOrNull()?.seq) }, onRename, onPin, onMute, archive, onDelete, onExport,
                        snippet = hits?.firstOrNull()?.snippet?.takeIf { query.isNotBlank() && !s.title.contains(query, ignoreCase = true) })
                }
            }
        }
        if (compact && moreOpen) {
            // P1-1: the expanded entries are a bounded scrollable overlay over the list area —
            // never inline rows — so they cannot squeeze or clip the list and footer on any
            // compact height; closing 更多 restores the full list.
            Column(Modifier.matchParentSize().clip(Radius.md).border(Hairline, c.borderL1, Radius.md)
                .background(c.bgLayer1).verticalScroll(rememberScrollState())) {
                SecondaryEntries(panels, onSettings, onOverview, onEngine, onAutomation, onPanel)
            }
        }
        }
        archived?.let { id ->
            Row(Modifier.padding(vertical = 4.dp).fillMaxWidth().heightIn(min = 44.dp).clip(Radius.md).background(c.toastBg).padding(start = 12.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.session_archived), Modifier.weight(1f), style = DshType.xs13, color = androidx.compose.ui.graphics.Color.White)
                Text(stringResource(R.string.undo), Modifier.clip(Radius.sm).pressable({ onArchive(id, false); archived = null }, Radius.sm).padding(horizontal = 12.dp, vertical = 10.dp),
                    style = DshType.xs13m, color = c.link)
            }
        }
        // dsh sidebar footer: the account launcher (avatar + name, or 更多 before sign-in) owns 设置.
        val account = io.github.jackwener.dsh.feature.account.LocalAccount.current
        if (account != null) Box(Modifier.padding(top = 4.dp)) { io.github.jackwener.dsh.feature.account.DrawerAccountRow(account) { onSettings(null) } }
        else PanelEntry(R.drawable.dsw_settings_outline, stringResource(R.string.settings)) { onSettings(null) }
        }
    }
}

/** The secondary drawer entries: extensions/overview/engine/automation/perms/privacy/settings + plugin panels. */
@Composable
private fun SecondaryEntries(
    panels: List<PanelPage>,
    onSettings: (String?) -> Unit,
    onOverview: () -> Unit,
    onEngine: () -> Unit,
    onAutomation: () -> Unit,
    onPanel: (String) -> Unit,
) {
    PanelEntry(R.drawable.dsw_cordis_plugin_outline, stringResource(R.string.drawer_plugins)) { onSettings("Extensions") }
    PanelEntry(R.drawable.dsw_folder_open_outline, stringResource(R.string.overview_title), onOverview)
    PanelEntry(R.drawable.dsw_gauge_outline, stringResource(R.string.engine_and_perms), onEngine)
    PanelEntry(R.drawable.dsw_clock_outline, stringResource(R.string.automation), onAutomation)
    PanelEntry(R.drawable.dsw_perm_workspace_write, stringResource(R.string.drawer_permissions)) { onSettings("Phone") }
    // Global privacy settings belong in the drawer; per-session approval records, grants and the
    // trajectory stay one tap away inside the conversation (top-bar security menu / view toggle).
    PanelEntry(R.drawable.dsw_perm_auto_review, stringResource(R.string.set_privacy)) { onSettings("Privacy") }
    PanelEntry(R.drawable.dsw_settings_outline, stringResource(R.string.settings)) { onSettings(null) }
    if (panels.isNotEmpty()) {
        Text(stringResource(R.string.drawer_panels), Modifier.padding(start = 8.dp, top = 10.dp, bottom = 2.dp), style = DshType.xs13m, color = Dsh.colors.labelTertiary)
        panels.forEach { p -> PanelEntry(PanelIcons.of(p.icon), p.displayTitle) { onPanel(p.id) } }
    }
}

@Composable
private fun PanelEntry(@DrawableRes icon: Int, label: String, onClick: () -> Unit) {
    val c = Dsh.colors
    Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).pressable(onClick, Radius.md).padding(horizontal = 8.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(24.dp).clip(Radius.sm).background(c.bgModule), contentAlignment = Alignment.Center) {
            DIcon(icon, size = 13.dp, tint = c.labelSecondary)
        }
        Text(label, style = DshType.s14, color = c.labelPrimary)
    }
}

@Composable
private fun SessionRow(
    s: SessionEntity, st: RowStatus, selected: Boolean, now: Long, onClick: () -> Unit,
    onRename: (String, String) -> Unit, onPin: (String, Boolean) -> Unit, onMute: (String, Boolean) -> Unit,
    onArchive: (String, Boolean) -> Unit, onDelete: (String) -> Unit, onExport: (String) -> Unit,
    snippet: String? = null,
) {
    val c = Dsh.colors
    val context = LocalContext.current
    var menu by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
        Box {
        Column(Modifier.fillMaxWidth().clip(Radius.md)
            .background(if (selected) c.sidebarActive else c.bgLayer1)
            .border(Hairline,
                if (selected) c.borderL2 else c.borderL1, Radius.md)
            .pressable(onClick, Radius.md, onLongClick = { menu = true }).padding(start = 8.dp)) {
        Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(16.dp), contentAlignment = Alignment.Center) {
                when {
                    st == RowStatus.Approval -> Box(Modifier.size(6.dp).clip(CircleShape).background(c.warn))
                    st == RowStatus.Question -> Box(Modifier.size(6.dp).clip(CircleShape).background(c.business))
                    st == RowStatus.Running -> Spinner(12.dp, c.labelTertiary)
                    st == RowStatus.Held -> DIcon(R.drawable.dsw_pause_outline, size = 12.dp, tint = c.labelTertiary)
                    s.unread -> Box(Modifier.size(6.dp).clip(CircleShape).background(c.business))
                    s.pinned -> DIcon(R.drawable.dsw_pin_outline, size = 12.dp, tint = c.labelCaption)
                }
            }
            Spacer(Modifier.width(6.dp))
            Text(s.title.ifBlank { stringResource(R.string.untitled) }, Modifier.weight(1f), style = DshType.s14.copy(lineHeight = DshType.xs13.lineHeight),
                color = if (s.archived) c.labelCaption else c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.width(8.dp))
            if (s.muted) {
                DIcon(R.drawable.dsw_bell_off_outline, size = 12.dp, tint = c.labelCaption, contentDescription = stringResource(R.string.session_muted))
                Spacer(Modifier.width(4.dp))
            }
            val trailing = when (st) {
                RowStatus.Approval -> stringResource(R.string.row_approval)
                RowStatus.Question -> stringResource(R.string.row_answer)
                else -> Fmt.relative(context, s.updatedAt, now)
            }
            Text(trailing, style = DshType.tiny10, color = if (st == RowStatus.Approval) c.warnLabel else c.labelTertiary, maxLines = 1)
            // Explicit "…" (spec §1.2): rename / pin / archive / delete are not long-press-only.
            IconBtn(R.drawable.dsw_ellipsis_outline, { menu = true }, size = 36.dp, iconSize = 14.dp, tint = c.labelTertiary,
                contentDescription = stringResource(R.string.more_actions))
        }
        if (snippet != null) Text(snippet, style = DshType.tiny10, color = c.labelTertiary,
            maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(end = 12.dp, bottom = 2.dp))
        }
        DMenu(menu, { menu = false }) {
            MenuItem(stringResource(if (s.pinned) R.string.unpin_session else R.string.pin_session), { menu = false; onPin(s.id, !s.pinned) }, R.drawable.dsw_pin_outline)
            MenuItem(stringResource(if (s.muted) R.string.unmute_session else R.string.mute_session), { menu = false; onMute(s.id, !s.muted) }, R.drawable.dsw_bell_off_outline)
            MenuItem(stringResource(R.string.rename), { menu = false; renaming = true }, R.drawable.dsw_edit_outline)
            MenuItem(stringResource(if (s.archived) R.string.unarchive_session else R.string.archive_session), { menu = false; onArchive(s.id, !s.archived) },
                if (s.archived) R.drawable.dsw_unarchive_outline else R.drawable.dsw_archive_outline)
            MenuItem(stringResource(R.string.export_session), { menu = false; onExport(s.id) }, R.drawable.dsw_share_outline)
            MenuDivider()
            MenuItem(stringResource(R.string.delete_session), { menu = false; deleting = true }, R.drawable.dsw_trash_outline, danger = true)
        }
    }
    if (renaming) {
        var title by remember { mutableStateOf(s.title) }
        DDialog({ renaming = false }, stringResource(R.string.rename), buttons = {
            DButton(stringResource(R.string.cancel), { renaming = false }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.save), { renaming = false; onRename(s.id, title.trim()) }, enabled = title.isNotBlank())
        }) { DInput(title, { title = it }) }
    }
    if (deleting) DDialog({ deleting = false }, stringResource(R.string.delete_session_title), buttons = {
        DButton(stringResource(R.string.cancel), { deleting = false }, variant = BtnVariant.Outline)
        DButton(stringResource(R.string.delete), { deleting = false; onDelete(s.id) }, variant = BtnVariant.Danger)
    }) { Text(stringResource(R.string.delete_session_body), style = DshType.s14, color = c.labelSecondary) }
}

/** Order sessions as a fork tree: branches appear right under the session they were made from. */
internal fun branchOrder(rows: List<io.github.jackwener.dsh.core.data.SessionEntity>): List<Pair<io.github.jackwener.dsh.core.data.SessionEntity, Int>> {
    val byId = rows.associateBy { it.id }
    val children = rows.filter { it.forkOf != null && byId.containsKey(it.forkOf) }.groupBy { it.forkOf!! }
    val out = ArrayList<Pair<io.github.jackwener.dsh.core.data.SessionEntity, Int>>(rows.size)
    val seen = HashSet<String>()
    fun visit(row: io.github.jackwener.dsh.core.data.SessionEntity, depth: Int) {
        if (!seen.add(row.id)) return
        out += row to depth
        children[row.id].orEmpty().forEach { visit(it, minOf(depth + 1, 2)) }
    }
    rows.forEach { if (it.forkOf == null || !byId.containsKey(it.forkOf)) visit(it, 0) }
    return out
}
