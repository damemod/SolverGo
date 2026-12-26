package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.capability.ScreenPrivacy
import io.github.jackwener.dsh.core.designsystem.dshBackground
import io.github.jackwener.dsh.core.designsystem.BtnSize
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.DSwitch
import io.github.jackwener.dsh.core.designsystem.DTopBar
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.SettingsCard
import io.github.jackwener.dsh.core.designsystem.SettingsGroupTitle
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.Spinner
import io.github.jackwener.dsh.core.designsystem.Tag
import io.github.jackwener.dsh.core.designsystem.Tone

/** Global screen redaction rules, inline in the privacy hub (applies to every app). */
@Composable
fun GlobalRedactionRules(vm: SettingsViewModel) {
    val c = Dsh.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    var pattern by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    SettingsGroupTitle(stringResource(R.string.privacy_global_patterns))
    Text(stringResource(R.string.privacy_global_patterns_desc), Modifier.padding(start = 4.dp, bottom = 8.dp),
        style = DshType.xs13, color = c.labelTertiary)
    SettingsCard {
        Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
            DInput(pattern, { pattern = it; invalid = false }, placeholder = stringResource(R.string.screen_privacy_pattern_hint), minHeight = 34.dp)
            if (invalid) Text(stringResource(R.string.screen_privacy_pattern_invalid), Modifier.padding(top = 4.dp), style = DshType.xs13, color = c.error)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.End) {
                DButton(stringResource(R.string.save), {
                    if (ScreenPrivacy.isValidPattern(pattern)) {
                        vm.addScreenRedaction(pattern); pattern = ""; invalid = false
                    } else invalid = true
                }, variant = BtnVariant.Outline, size = BtnSize.Sm)
            }
        }
        s.screenRedactionPatterns.forEach { p ->
            SettingsRow(p, "", divider = true, trailing = {
                DButton(stringResource(R.string.screen_privacy_pattern_remove), { vm.removeScreenRedaction(p) },
                    variant = BtnVariant.Outline, size = BtnSize.Sm)
            })
        }
    }
}

/** 分应用隐私的完整子页：自带顶栏与 LazyColumn，长应用列表不再和主隐私页的滚动叠在一起。 */
@Composable
fun AppPrivacyListScreen(onBack: () -> Unit, onOpen: (String) -> Unit, onOpenNotes: () -> Unit, vm: SettingsViewModel = hiltViewModel()) {
    val c = Dsh.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    val loaded by vm.installedApps.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.loadInstalledApps() }
    var q by remember { mutableStateOf("") }
    Column(Modifier.fillMaxSize().dshBackground().statusBarsPadding().imePadding()) {
        DTopBar(stringResource(R.string.privacy_per_app), onBack)
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp).navigationBarsPadding()) {
            item {
                Text(stringResource(R.string.privacy_per_app_desc), Modifier.padding(start = 4.dp, bottom = 8.dp),
                    style = DshType.xs13, color = c.labelTertiary)
                Box(Modifier.padding(bottom = 8.dp)) {
                    DInput(q, { q = it }, placeholder = stringResource(R.string.search), minHeight = 34.dp)
                }
                // App 经验 belongs to the same per-app channel, not a separate row in the main privacy page.
                SettingsCard(Modifier.padding(bottom = 12.dp)) {
                    SettingsRow(stringResource(R.string.privacy_app_notes), stringResource(R.string.privacy_app_notes_desc),
                        divider = false, onClick = onOpenNotes,
                        trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
                }
            }
            if (loaded == null) {
                item { Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) { Spinner(20.dp) } }
            } else {
                val shown = loaded.orEmpty().filter { q.isBlank() || it.first.contains(q, true) || it.second.contains(q, true) }
                items(shown, key = { it.second }) { (label, pkg) ->
                    val blocked = pkg in s.screenBlocked
                    val notifBlocked = pkg in s.notificationBlocked
                    val patterns = s.screenRedactionByApp[pkg].orEmpty().size
                    SettingsCard(Modifier.padding(bottom = 6.dp)) {
                        SettingsRow(label, pkg, divider = false, onClick = { onOpen(pkg) },
                            trailing = {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    if (blocked) Tag(stringResource(R.string.privacy_status_blocked), Tone.Error)
                                    if (notifBlocked) Tag(stringResource(R.string.privacy_status_notif), Tone.Warn)
                                    if (patterns > 0) Tag(stringResource(R.string.privacy_status_patterns, patterns), Tone.Neutral)
                                    DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary)
                                }
                            })
                    }
                }
            }
            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

/** One app's privacy policy: screen access, notification access, its own redaction rules and app notes. */
@Composable
fun AppPrivacyDetailScreen(
    pkg: String,
    onBack: () -> Unit,
    onOpenNotes: (String) -> Unit,
    vm: SettingsViewModel = hiltViewModel(),
) {
    val c = Dsh.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    val loaded by vm.installedApps.collectAsStateWithLifecycle()
    LaunchedEffect(Unit) { vm.loadInstalledApps() }
    val label = loaded.orEmpty().firstOrNull { it.second == pkg }?.first ?: pkg
    var pattern by remember { mutableStateOf("") }
    var invalid by remember { mutableStateOf(false) }
    val patterns = s.screenRedactionByApp[pkg].orEmpty()
    Column(Modifier.fillMaxSize().dshBackground().statusBarsPadding().imePadding()) {
        DTopBar(label, onBack)
        LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp).navigationBarsPadding()) {
            item { Text(pkg, Modifier.padding(start = 4.dp, top = 4.dp, bottom = 12.dp), style = DshType.xs13, color = c.labelTertiary) }
            item { SettingsGroupTitle(stringResource(R.string.privacy_permissions)) }
            item {
                SettingsCard(Modifier.padding(bottom = 12.dp)) {
                    SettingsRow(stringResource(R.string.privacy_allow_screen), stringResource(R.string.privacy_allow_screen_desc),
                        divider = true, trailing = { DSwitch(pkg !in s.screenBlocked, { vm.toggleScreenBlocked(pkg) }) })
                    SettingsRow(stringResource(R.string.privacy_allow_notifications), stringResource(R.string.privacy_allow_notifications_desc),
                        divider = false, trailing = { DSwitch(pkg !in s.notificationBlocked, { vm.toggleNotificationApp(pkg) }) })
                }
            }
            item { SettingsGroupTitle(stringResource(R.string.privacy_app_patterns)) }
            item {
                Text(stringResource(R.string.privacy_app_patterns_desc), Modifier.padding(start = 4.dp, bottom = 8.dp),
                    style = DshType.xs13, color = c.labelTertiary)
            }
            item {
                Box(Modifier.padding(bottom = 4.dp)) {
                    DInput(pattern, { pattern = it; invalid = false }, placeholder = stringResource(R.string.screen_privacy_pattern_hint), minHeight = 34.dp)
                }
            }
            item {
                Row(Modifier.fillMaxWidth().padding(bottom = 4.dp), horizontalArrangement = Arrangement.End) {
                    DButton(stringResource(R.string.save), {
                        if (ScreenPrivacy.isValidPattern(pattern)) {
                            vm.addScreenRedactionForApp(pkg, pattern); pattern = ""; invalid = false
                        } else invalid = true
                    }, variant = BtnVariant.Outline, size = BtnSize.Sm)
                }
            }
            if (invalid) item { Text(stringResource(R.string.screen_privacy_pattern_invalid), style = DshType.xs13, color = c.error) }
            if (patterns.isEmpty()) item {
                Text(stringResource(R.string.privacy_app_patterns_empty), Modifier.padding(start = 4.dp, top = 4.dp, bottom = 8.dp),
                    style = DshType.xs13, color = c.labelTertiary)
            } else items(patterns) { p ->
                SettingsRow(p, "", trailing = {
                    DButton(stringResource(R.string.screen_privacy_pattern_remove), { vm.removeScreenRedactionForApp(pkg, p) },
                        variant = BtnVariant.Outline, size = BtnSize.Sm)
                })
            }
            item { SettingsGroupTitle(stringResource(R.string.privacy_app_notes)) }
            item {
                SettingsCard(Modifier.padding(bottom = 12.dp)) {
                    SettingsRow(stringResource(R.string.privacy_app_notes), stringResource(R.string.privacy_app_notes_desc),
                        divider = false, onClick = { onOpenNotes(pkg) },
                        trailing = { DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary) })
                }
            }
            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}
