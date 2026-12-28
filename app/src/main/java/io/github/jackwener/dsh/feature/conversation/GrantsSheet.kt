package io.github.jackwener.dsh.feature.conversation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.DshSheet
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.session.ScopeGrants
import io.github.jackwener.dsh.core.session.ScopeKey
import io.github.jackwener.dsh.core.session.ApprovedCall
import io.github.jackwener.dsh.core.session.IntentGrants

/**
 * the conversation's active scope grants (授权列表) with live revoke.
 *
 * Each row is one "始终允许" the user gave: a tool plus the resource derived from the approved
 * call, and when it expires. Revoking here is immediate — the next matching call shows a card.
 */
@Composable
fun GrantsSheet(grants: List<ScopeGrants.Grant>, onRevoke: (ScopeKey) -> Unit, onRevokeAll: () -> Unit, onDismiss: () -> Unit,
                approvedCalls: List<ApprovedCall> = emptyList(), onRevokeApproved: (ApprovedCall) -> Unit = {},
                experienceEnabled: Boolean = true, onExperienceEnabled: (Boolean) -> Unit = {},
                screenTrusted: Map<String, Long> = emptyMap(), onRevokeScreenTarget: (String) -> Unit = {},
                intentGrants: List<IntentGrants.Grant> = emptyList(), onRevokeIntent: (String) -> Unit = {}) {
    val c = Dsh.colors
    DshSheet(onDismiss, title = stringResource(R.string.grants_sheet_title), trailing = {
        if (grants.isNotEmpty() || intentGrants.isNotEmpty()) DButton(stringResource(R.string.grants_revoke_all), onRevokeAll,
            variant = BtnVariant.Ghost, size = BtnSize.Sm)
    }) {
        if (grants.isEmpty() && intentGrants.isEmpty() && approvedCalls.isEmpty() && screenTrusted.isEmpty() && !experienceEnabled) {
            Text(stringResource(R.string.grants_empty), style = DshType.xs13, color = io.github.jackwener.dsh.core.designsystem.Dsh.colors.labelTertiary)
        } else {
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                if (approvedCalls.isNotEmpty()) {
                    item {
                        Text(stringResource(R.string.grants_approved_calls), style = DshType.xs13m, color = c.labelSecondary)
                    }
                    items(approvedCalls, key = { it.tool + "\u0000" + it.argsDigest + "\u0000" + it.intentDigest }) { call ->
                        SettingsCard {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Tag(call.tool, mono = true)
                                Text(stringResource(R.string.grants_approved_call_note), Modifier.weight(1f),
                                    style = DshType.xs13, color = c.labelTertiary)
                                DButton(stringResource(R.string.grants_revoke), { onRevokeApproved(call) },
                                    variant = BtnVariant.Outline, size = BtnSize.Sm)
                            }
                        }
                    }
                }
                items(grants, key = { it.scope.tool + "\u0000" + it.scope.resource }) { g -> GrantRow(g, onRevoke) }
                if (screenTrusted.isNotEmpty()) {
                    item { Text(stringResource(R.string.grants_screen_targets), style = DshType.xs13m, color = c.labelSecondary) }
                    items(screenTrusted.keys.toList(), key = { it }) { key ->
                        SettingsCard {
                            Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Tag("screen_tap", mono = true)
                                Text(stringResource(R.string.grants_screen_target_note), Modifier.weight(1f),
                                    style = DshType.xs13, color = c.labelTertiary, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                                DButton(stringResource(R.string.grants_revoke), { onRevokeScreenTarget(key) },
                                    variant = BtnVariant.Outline, size = BtnSize.Sm)
                            }
                        }
                    }
                }
                if (intentGrants.isNotEmpty()) {
                    item { Text(stringResource(R.string.grants_intent_title), style = DshType.xs13m, color = c.labelSecondary) }
                    items(intentGrants, key = { it.id }) { g -> IntentGrantRow(g, onRevokeIntent) }
                }
            }
        }
    }
}

@Composable
private fun GrantRow(g: ScopeGrants.Grant, onRevoke: (ScopeKey) -> Unit) {
    val c = Dsh.colors
    val context = androidx.compose.ui.platform.LocalContext.current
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
            Text(stringResource(R.string.grants_intent_note), style = DshType.mono11, color = c.labelTertiary)
        }
    }
}

@Composable
private fun scopeDisplay(scope: ScopeKey): String =
    resourceDisplay(scope.resource)

@Composable
private fun resourceDisplay(resource: String): String =
    if (resource == ScopeKey.ANY) stringResource(R.string.grants_scope_any) else resource
