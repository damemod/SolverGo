package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.BuildConfig
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshSheet
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.session.ApprovedCall
import io.github.jackwener.dsh.core.session.ApprovedCalls
import io.github.jackwener.dsh.core.session.GrantsSummary
import io.github.jackwener.dsh.core.session.IntentGrants
import io.github.jackwener.dsh.core.session.ScopeGrants
import io.github.jackwener.dsh.core.session.ScopeKey

/**
 * 授权与记忆 (B02 P-A1-06/08/09): everything the panel shows is grouped by its real scope —
 * this conversation's scope + task grants, globally remembered exact calls, this conversation's
 * trusted screen targets, and the global experience switch. The count and "全部撤销" cover all
 * four grant families; revoking is immediate and never a fake success.
 */
@Composable
fun GrantsSheet(grants: List<ScopeGrants.Grant>, onRevoke: (ScopeKey) -> Unit, onRevokeAll: () -> Unit, onDismiss: () -> Unit,
                approvedCalls: List<ApprovedCall> = emptyList(), onRevokeApproved: (ApprovedCall) -> Unit = {},
                experienceEnabled: Boolean = true, onExperienceEnabled: (Boolean) -> Unit = {},
                screenTrusted: Map<String, Long> = emptyMap(), screenEpoch: Long = 0L,
                onRevokeScreenTarget: (String) -> Unit = {},
                intentGrants: List<IntentGrants.Grant> = emptyList(), onRevokeIntent: (String) -> Unit = {}) {
    val c = Dsh.colors
    val context = LocalContext.current
    // The sheet counts what it shows: remembered calls filtered by TTL/app version, screen targets
    // by the current epoch (display only — matching still lives in ApprovedCalls.matches).
    val calls = remember(approvedCalls) { ApprovedCalls.displayable(approvedCalls, System.currentTimeMillis(), BuildConfig.VERSION_CODE) }
    val counts = remember(grants, intentGrants, calls, screenTrusted, screenEpoch) {
        GrantsSummary.count(grants.size, intentGrants.size, calls, screenTrusted = screenTrusted, screenEpoch = screenEpoch)
    }
    DshSheet(onDismiss, title = stringResource(R.string.grants_sheet_title), trailing = {
        if (counts.hasRevocable) DButton(stringResource(R.string.grants_revoke_all), onRevokeAll,
            variant = BtnVariant.Ghost, size = BtnSize.Sm)
    }) {
        if (!counts.hasRevocable && !experienceEnabled) {
            Text(stringResource(R.string.grants_empty), style = DshType.xs13, color = c.labelTertiary)
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (counts.hasRevocable) {
                    // 1. 本对话授权: scope grants and task-scoped intent grants, each row with its
                    //    own expiry and revoke.
                    if (grants.isNotEmpty() || intentGrants.isNotEmpty()) {
                        item { Text(stringResource(R.string.grants_scope_title), style = DshType.xs13m, color = c.labelSecondary) }
                    }
                    items(grants, key = { it.scope.tool + "\u0000" + it.scope.resource }) { g -> GrantRow(g, onRevoke) }
                    if (intentGrants.isNotEmpty()) {
                        item { Text(stringResource(R.string.grants_intent_title), style = DshType.xs13m, color = c.labelSecondary) }
                        items(intentGrants, key = { it.id }) { g -> IntentGrantRow(g, onRevokeIntent) }
                    }
                    // 2. 已记住的调用（全局）: one row per foreground app; the LazyColumn key includes
                    //    foreground so the same call in two apps never collides or revokes the wrong row.
                    if (calls.isNotEmpty()) {
                        item { Text(stringResource(R.string.grants_approved_calls), style = DshType.xs13m, color = c.labelSecondary) }
                        items(calls, key = { it.tool + "\u0000" + it.argsDigest + "\u0000" + it.intentDigest + "\u0000" + (it.foreground ?: "") }) { call ->
                            ApprovedCallRow(call, onRevokeApproved)
                        }
                    }
                    // 3. 屏幕信任（本对话）: current-epoch targets are effective; older-epoch rows
                    //    stay visible with a revoke entry so old data never strands.
                    if (screenTrusted.isNotEmpty()) {
                        item { Text(stringResource(R.string.grants_screen_targets), style = DshType.xs13m, color = c.labelSecondary) }
                        items(screenTrusted.entries.toList(), key = { it.key }) { e ->
                            ScreenTargetRow(e.key, e.value == screenEpoch, onRevokeScreenTarget)
                        }
                    }
                } else {
                    item { Text(stringResource(R.string.grants_empty), style = DshType.xs13, color = c.labelTertiary) }
                }
                // 4. 经验免审（全局）: a switch, not a grant — visible state, outside the count.
                item {
                    SettingsCard {
                        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Column(Modifier.weight(1f)) {
                                Text(stringResource(R.string.grants_experience_toggle), style = DshType.s14m, color = c.labelPrimary)
                                Text(stringResource(R.string.grants_experience_desc), style = DshType.xxs12, color = c.labelTertiary)
                            }
                            io.github.jackwener.dsh.core.designsystem.DSwitch(experienceEnabled, onExperienceEnabled)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GrantRow(g: ScopeGrants.Grant, onRevoke: (ScopeKey) -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    val until = remember(g.expiresAt) { Fmt.stamp(context, g.expiresAt) }
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tag(g.scope.tool, mono = true)
                Text(scopeDisplay(g.scope), style = DshType.mono13, color = c.labelSecondary, modifier = Modifier.weight(1f))
                DButton(stringResource(R.string.grants_revoke), { onRevoke(g.scope) }, variant = BtnVariant.Outline, size = BtnSize.Sm)
            }
            Text(stringResource(R.string.grants_until, until), style = DshType.mono11, color = c.labelTertiary)
        }
    }
}

/** One task-scoped bundle: every tool it covers plus the shared resource, revoked as a whole. */
@Composable
private fun IntentGrantRow(g: IntentGrants.Grant, onRevoke: (String) -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    SettingsCard {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(g.scopes.map { it.tool }.distinct().joinToString(", "), style = DshType.mono13, color = c.labelSecondary,
                    modifier = Modifier.weight(1f))
                DButton(stringResource(R.string.grants_revoke), { onRevoke(g.id) }, variant = BtnVariant.Outline, size = BtnSize.Sm)
            }
            // Every predicate the grant covers: a task plan may list several resources.
            g.scopes.map { it.resource }.distinct().forEach { r ->
                Text(resourceDisplay(r), style = DshType.mono13, color = c.labelTertiary)
            }
            Text(stringResource(R.string.grants_until, remember(g.expiresAt) { Fmt.stamp(context, g.expiresAt) }),
                style = DshType.mono11, color = c.labelTertiary)
            // The note carries the grant's real TTL from its own grantedAt/expiresAt, never a hardcoded 30.
            Text(stringResource(R.string.grants_intent_note, ((g.expiresAt - g.grantedAt) / 60_000L).toInt()),
                style = DshType.mono11, color = c.labelTertiary)
        }
    }
}

/** One remembered exact call (global): tool, foreground app it was ratified in, expiry, revoke. */
@Composable
private fun ApprovedCallRow(call: ApprovedCall, onRevoke: (ApprovedCall) -> Unit) {
    val c = Dsh.colors
    val context = LocalContext.current
    val app = remember(call.foreground) {
        call.foreground?.takeIf { it.isNotBlank() }?.let { pkg ->
            runCatching { context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(pkg, 0)).toString() }
                .getOrDefault(pkg)
        } ?: call.foreground.orEmpty()
    }
    val until = remember(call.lastAt) { Fmt.stamp(context, call.lastAt + ApprovedCalls.TTL_MS) }
    SettingsCard {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tag(call.tool, mono = true)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.grants_approved_call_app, app), style = DshType.xs13, color = c.labelTertiary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stringResource(R.string.grants_until, until), style = DshType.mono11, color = c.labelTertiary)
            }
            DButton(stringResource(R.string.grants_revoke), { onRevoke(call) }, variant = BtnVariant.Outline, size = BtnSize.Sm)
        }
    }
}

@Composable
private fun ScreenTargetRow(key: String, active: Boolean, onRevoke: (String) -> Unit) {
    val c = Dsh.colors
    SettingsCard {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Tag("screen_tap", mono = true)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.grants_screen_target_note), style = DshType.xs13, color = c.labelTertiary,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (!active) Text(stringResource(R.string.grants_screen_target_stale), style = DshType.xxs12, color = c.labelTertiary)
            }
            DButton(stringResource(R.string.grants_revoke), { onRevoke(key) }, variant = BtnVariant.Outline, size = BtnSize.Sm)
        }
    }
}

@Composable
private fun scopeDisplay(scope: ScopeKey): String =
    resourceDisplay(scope.resource)

@Composable
private fun resourceDisplay(resource: String): String =
    if (resource == ScopeKey.ANY) stringResource(R.string.grants_scope_any) else resource
