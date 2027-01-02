package io.github.jackwener.dsh.feature.settings

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.CapabilityHub
import io.github.jackwener.dsh.core.capability.tools.safRootsStore
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.DotKind
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.StateDot
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.model.ToolGroup
import io.github.jackwener.dsh.core.platform.ControlMode
import io.github.jackwener.dsh.core.platform.adb.LocalAdbState
import io.github.jackwener.dsh.nav.AgentScreenRoute
import io.github.jackwener.dsh.nav.EngineRoute
import io.github.jackwener.dsh.nav.EngineTabs
import io.github.jackwener.dsh.nav.Route
import io.github.jackwener.dsh.nav.SectionRoute
import io.github.jackwener.dsh.nav.StorageAccessRoute

/*
 * 能力与边界 (B01): one read-only page answering "what can it do here, what asks first, what it
 * will not do". It aggregates the same facts the settings pages show (ShellGuide, LocalAdb,
 * PermissionCatalog, SafRootsStore, CapabilityHub) — it never grants, connects or probes anything.
 */

/** Which screen-control path this device currently offers (drives the 屏幕操控 row). */
enum class ScreenChannel { Shizuku, Adb, A11y, Checking, None }

/**
 * The boundary page's own, deliberately stricter readiness reading (B01): Auto prefers Shizuku,
 * then ADB, then accessibility, and an ADB connection still in progress is reported as checking,
 * never as ready. [ControlSection] keeps its existing inline judgement (SettingsScreen.kt), which
 * is more permissive; the boundary page must not promise readiness the control section may then
 * correct — so background-screen rows additionally require a ready shell. Intentionally two
 * sources; if they ever merge, this bar is the one to keep (B01-R1 P2-2).
 */
fun screenChannelStatus(
    mode: ControlMode,
    shizukuReady: Boolean,
    adbReady: Boolean,
    adbChecking: Boolean,
    a11yOn: Boolean,
): ScreenChannel = when (mode) {
    ControlMode.Auto -> when {
        shizukuReady -> ScreenChannel.Shizuku
        adbReady -> ScreenChannel.Adb
        a11yOn -> ScreenChannel.A11y
        adbChecking -> ScreenChannel.Checking
        else -> ScreenChannel.None
    }
    ControlMode.Shizuku -> if (shizukuReady) ScreenChannel.Shizuku else ScreenChannel.None
    ControlMode.Adb -> when {
        adbReady -> ScreenChannel.Adb
        adbChecking -> ScreenChannel.Checking
        else -> ScreenChannel.None
    }
    ControlMode.Accessibility -> if (a11yOn) ScreenChannel.A11y else ScreenChannel.None
}

/** The 后台屏幕 row: actually usable, merely switched off, or needing Shizuku. */
enum class BackgroundScreenStatus { On, Off, NeedsShizuku }

/** Background screen needs Shizuku AND the mode must allow it; the switch alone is not usable. */
fun backgroundScreenStatus(mode: ControlMode, shizukuReady: Boolean, enabled: Boolean): BackgroundScreenStatus = when {
    !mode.backgroundScreen || !shizukuReady -> BackgroundScreenStatus.NeedsShizuku
    !enabled -> BackgroundScreenStatus.Off
    else -> BackgroundScreenStatus.On
}

/** One 内置能力 row: how many registered tools belong to the group and whether it is enabled. */
data class GroupSummary(val group: ToolGroup, val count: Int, val enabled: Boolean)

/**
 * Every [ToolGroup.entries] in enum order (stable), empty groups included with a zero count — a
 * future tool group must never be missing from the page just because it has no tools yet.
 */
fun groupSummaries(groups: Collection<ToolGroup>, enabled: Set<ToolGroup>): List<GroupSummary> {
    val counts = groups.groupingBy { it }.eachCount()
    return ToolGroup.entries.map { GroupSummary(it, counts[it] ?: 0, it in enabled) }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface CapabilityHubEntryPoint {
    fun capabilityHub(): CapabilityHub
}

fun capabilityHubOf(context: Context): CapabilityHub =
    EntryPointAccessors.fromApplication(context.applicationContext, CapabilityHubEntryPoint::class.java).capabilityHub()

/** Read-only boundary page body, rendered by [SettingsSectionScreen] as `SettingsSection.Capability` (v0.3);
 *  [open] is the plain navigate used by every other page. */
@Composable
fun CapabilityBoundariesSection(open: (Route) -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val context = LocalContext.current
    val c = Dsh.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    val (_, shizuku) = rememberShellState()
    val adb = remember { localAdbOf(context) }
    val adbState by adb.state.collectAsStateWithLifecycle()
    val tick = resumeTick()
    val a11yOn = remember(tick) { PermissionCatalog.byId("accessibility")?.check(context) == true }
    val availablePerms = remember(tick) { PermissionCatalog.all.filter { it.available(context) } }
    // One slot keyed on the catalog snapshot (which recomputes on every resume tick), not a
    // remember per element inside a filter lambda — list growth can't strand stale slots (P2-4).
    val grantedPerms = remember(availablePerms, tick) { availablePerms.filter { it.check(context) } }
    val store = remember { safRootsStore(context) }
    val roots by store.roots.collectAsStateWithLifecycle()
    val toolGroups = remember { capabilityHubOf(context).allTools.values.map { it.group } }
    val summaries = remember(toolGroups, s.enabledGroups) { groupSummaries(toolGroups, s.enabledGroups) }

    val channel = screenChannelStatus(s.controlMode, shizuku.ready, adbState.ready,
        adbState is LocalAdbState.Connecting, a11yOn)
    val bg = backgroundScreenStatus(s.controlMode, shizuku.ready, s.agentScreen)
    val channelReady = channel != ScreenChannel.None && channel != ScreenChannel.Checking

    val chevron: @Composable () -> Unit = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) }
        SettingsGroupTitle(stringResource(R.string.capability_sec_available))
        SettingsCard {
            SettingsRow(stringResource(R.string.capability_row_control),
                when (channel) {
                    ScreenChannel.Shizuku -> stringResource(R.string.control_shizuku) + " · " + stringResource(R.string.control_ready)
                    ScreenChannel.Adb -> stringResource(R.string.control_adb) + " · " + stringResource(R.string.control_ready)
                    ScreenChannel.A11y -> stringResource(R.string.control_accessibility) + " · " + stringResource(R.string.control_a11y_on)
                    ScreenChannel.Checking -> stringResource(R.string.control_adb) + " · " + stringResource(R.string.adb_state_connecting)
                    ScreenChannel.None -> stringResource(R.string.control_not_ready)
                },
                divider = false,
                onClick = { open(SectionRoute(SettingsSection.Control.name)) },
                leading = { StateDot(if (channelReady) DotKind.Done else DotKind.Idle) },
                trailing = chevron)
            SettingsRow(stringResource(R.string.capability_row_bg),
                stringResource(when (bg) {
                    BackgroundScreenStatus.On -> R.string.control_a11y_on
                    BackgroundScreenStatus.Off -> R.string.control_a11y_off
                    BackgroundScreenStatus.NeedsShizuku -> R.string.shz_strip
                }),
                onClick = { open(AgentScreenRoute) },
                leading = { StateDot(if (bg == BackgroundScreenStatus.On) DotKind.Done else DotKind.Idle) },
                trailing = chevron)
            SettingsRow(stringResource(R.string.capability_row_files),
                if (roots.isEmpty()) stringResource(R.string.capability_saf_roots_off)
                else stringResource(R.string.capability_saf_roots_on, roots.size),
                onClick = { open(StorageAccessRoute) },
                trailing = chevron)
            SettingsRow(stringResource(R.string.set_phone),
                stringResource(R.string.capability_perms_summary, grantedPerms.size, availablePerms.size),
                onClick = { open(EngineRoute(EngineTabs.PERMISSIONS)) },
                trailing = chevron)
        }

        SettingsGroupTitle(stringResource(R.string.capability_sec_builtin))
        SettingsCard {
            summaries.forEachIndexed { i, g ->
                val (title, _) = groupLabel(g.group)
                SettingsRow(stringResource(title), divider = i > 0, trailing = {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!g.enabled) Tag(stringResource(R.string.capability_group_disabled))
                        Text(stringResource(R.string.capability_group_count, g.count), style = DshType.xs13, color = c.labelTertiary)
                    }
                })
            }
            SettingsRow(stringResource(R.string.capability_manage),
                stringResource(R.string.capability_manage_desc, ToolGroup.entries.size, toolGroups.size),
                onClick = { open(SectionRoute(SettingsSection.Agent.name)) },
                trailing = chevron)
        }

        SettingsGroupTitle(stringResource(R.string.capability_sec_confirm))
        SettingsCard {
            SettingsRow(stringResource(R.string.capability_rule_dangerous), stringResource(R.string.capability_rule_dangerous_desc), divider = false)
            SettingsRow(stringResource(R.string.capability_rule_confirm), stringResource(R.string.capability_rule_confirm_desc))
            SettingsRow(stringResource(R.string.capability_rule_shell), stringResource(R.string.capability_rule_shell_desc))
            SettingsRow(stringResource(R.string.capability_rule_unattended), stringResource(R.string.capability_rule_unattended_desc))
        }

        SettingsGroupTitle(stringResource(R.string.capability_sec_limits))
        SettingsCard {
            SettingsRow(stringResource(R.string.capability_no_root), stringResource(R.string.capability_no_root_desc), divider = false)
            SettingsRow(stringResource(R.string.capability_no_all_files), stringResource(R.string.capability_no_all_files_desc))
            SettingsRow(stringResource(R.string.capability_no_permission_data), stringResource(R.string.capability_no_permission_data_desc))
        }
}
