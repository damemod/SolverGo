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
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone
import io.github.jackwener.dsh.core.session.ScopeGrants
import io.github.jackwener.dsh.core.session.ScopeKey

/**
 * the conversation's active scope grants (授权列表) with live revoke.
 *
 * Each row is one "始终允许" the user gave: a tool plus the resource derived from the approved
 * call, and when it expires. Revoking here is immediate — the next matching call shows a card.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GrantsSheet(grants: List<ScopeGrants.Grant>, onRevoke: (ScopeKey) -> Unit, onRevokeAll: () -> Unit, onDismiss: () -> Unit) {
    val c = Dsh.colors
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    ModalBottomSheet(onDismiss, sheetState = sheet, containerColor = c.bgLayer2,
        shape = Radius.panel.copy(bottomStart = CornerSize(0.dp), bottomEnd = CornerSize(0.dp)),
        scrimColor = c.scrim, tonalElevation = 0.dp) {
        Column(Modifier.fillMaxWidth().heightIn(max = (LocalConfiguration.current.screenHeightDp * 0.85f).dp)
            .navigationBarsPadding().padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.grants_sheet_title), style = DshType.s14m, color = c.labelPrimary, modifier = Modifier.weight(1f))
                if (grants.isNotEmpty()) TextButton(onClick = onRevokeAll) {
                    Text(stringResource(R.string.grants_revoke_all), style = DshType.xs13, color = c.labelSecondary)
                }
            }
            if (grants.isEmpty()) {
                Text(stringResource(R.string.grants_empty), style = DshType.xs13, color = c.labelTertiary)
                return@Column
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(grants, key = { it.scope.tool + "\u0000" + it.scope.resource }) { g -> GrantRow(g, onRevoke) }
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
                TextButton(onClick = { onRevoke(g.scope) }) {
                    Text(stringResource(R.string.grants_revoke), style = DshType.xs13, color = c.labelSecondary)
                }
            }
            Text(stringResource(R.string.grants_until, until), style = DshType.mono11, color = c.labelTertiary)
        }
    }
}

@Composable
private fun scopeDisplay(scope: ScopeKey): String =
    if (scope.resource == ScopeKey.ANY) stringResource(R.string.grants_scope_any) else scope.resource
