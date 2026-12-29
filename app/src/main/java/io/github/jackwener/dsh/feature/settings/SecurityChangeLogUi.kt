package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshSheet
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Fmt
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsRow

/** Read-only in-app audit of security setting changes; always shows the current settings truth. */
@Composable
internal fun SecurityChangeLogRow(vm: SettingsViewModel = hiltViewModel()) {
    val c = Dsh.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    SettingsCard {
        SettingsRow(
            stringResource(R.string.security_changes_title),
            stringResource(R.string.security_changes_desc),
            divider = false,
            onClick = { open = true },
            trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) },
        )
    }
    if (open) {
        DshSheet({ open = false }, title = stringResource(R.string.security_changes_title)) {
            if (s.securityChanges.isEmpty()) {
                Text(stringResource(R.string.security_changes_empty), style = DshType.xs13, color = c.labelTertiary)
            } else {
                LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(s.securityChanges.asReversed(), key = { "${it.time}-${it.key}" }) { change ->
                        Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Text(Fmt.dateTime(change.time), style = DshType.xs13, color = c.labelTertiary)
                            Text("${securityChangeLabel(change.key)} · ${change.summary}", style = DshType.s14, color = c.labelPrimary)
                        }
                    }
                }
            }
        }
    }
}

/** Readable name for a logged security setting; unknown keys stay verbatim so nothing is hidden. */
@Composable
private fun securityChangeLabel(key: String): String = when (key) {
    "notificationBlocked" -> stringResource(R.string.security_change_notification_blocked)
    "screenBlocked" -> stringResource(R.string.security_change_screen_blocked)
    "screenRedaction" -> stringResource(R.string.security_change_screen_redaction)
    "screenRedactionByApp" -> stringResource(R.string.security_change_screen_redaction_by_app)
    "safRoots" -> stringResource(R.string.security_change_saf_roots)
    "isolationMode" -> stringResource(R.string.security_change_isolation_mode)
    "defaultFullCapability" -> stringResource(R.string.security_change_default_full_capability)
    "defaultPreset" -> stringResource(R.string.security_change_default_preset)
    "shadowMode" -> stringResource(R.string.security_change_shadow_mode)
    "automationPaused" -> stringResource(R.string.security_change_automation_paused)
    "memoryEnabled" -> stringResource(R.string.security_change_memory_enabled)
    "experienceEnabled" -> stringResource(R.string.security_change_experience_enabled)
    "pluginRegistry" -> stringResource(R.string.security_change_plugin_registry)
    else -> key
}
