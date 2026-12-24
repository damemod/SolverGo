package io.github.jackwener.dsh.feature.settings

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.CustomThemePack
import io.github.jackwener.dsh.core.designsystem.DButton
import io.github.jackwener.dsh.core.designsystem.DDialog
import io.github.jackwener.dsh.core.designsystem.DIcon
import io.github.jackwener.dsh.core.designsystem.DInput
import io.github.jackwener.dsh.core.designsystem.Dsh
import io.github.jackwener.dsh.core.designsystem.DshType
import io.github.jackwener.dsh.core.designsystem.Hairline
import io.github.jackwener.dsh.core.designsystem.HDivider
import io.github.jackwener.dsh.core.designsystem.IconBtn
import io.github.jackwener.dsh.core.designsystem.Radius
import io.github.jackwener.dsh.core.designsystem.SettingsRow
import io.github.jackwener.dsh.core.designsystem.ThemePack
import io.github.jackwener.dsh.core.designsystem.ThemePacks
import io.github.jackwener.dsh.core.designsystem.pressable

/** Swatch seeds for a custom pack: calm, slightly muted hues that sit well with the Minimal neutrals. */
private val ACCENT_SEEDS = listOf(0x3F6FE0L, 0x2F9E68L, 0x4B8FA8L, 0x9B6BD6L, 0xB56A1BL, 0xC26A4AL, 0xC94F7CL, 0x5B6470L)

@Composable
fun themePackName(id: String, custom: List<CustomThemePack>): String = when {
    id == ThemePacks.CLASSIC -> stringResource(R.string.theme_pack_classic)
    id == ThemePacks.INK -> stringResource(R.string.theme_pack_ink)
    id == ThemePacks.DUSK -> stringResource(R.string.theme_pack_dusk)
    id == ThemePacks.WARM -> stringResource(R.string.theme_pack_warm)
    id == ThemePacks.BORDERLESS -> stringResource(R.string.theme_pack_borderless)
    id.startsWith(ThemePacks.CUSTOM_PREFIX) -> custom.firstOrNull { it.id == id }?.name ?: stringResource(R.string.theme_pack_minimal)
    else -> stringResource(R.string.theme_pack_minimal)
}

@Composable
private fun builtInPackName(id: String): String = when (id) {
    ThemePacks.CLASSIC -> stringResource(R.string.theme_pack_classic)
    ThemePacks.INK -> stringResource(R.string.theme_pack_ink)
    ThemePacks.DUSK -> stringResource(R.string.theme_pack_dusk)
    ThemePacks.WARM -> stringResource(R.string.theme_pack_warm)
    ThemePacks.BORDERLESS -> stringResource(R.string.theme_pack_borderless)
    else -> stringResource(R.string.theme_pack_minimal)
}

/** 外观 → 主题包: one compact row; the dialog owns selecting, creating, editing and deleting custom packs. */
@Composable
fun ThemePackSettingsRow(vm: SettingsViewModel) {
    val c = Dsh.colors
    val s by vm.settings.collectAsStateWithLifecycle()
    var open by remember { mutableStateOf(false) }
    SettingsRow(stringResource(R.string.theme_pack), stringResource(R.string.theme_pack_desc), onClick = { open = true }, trailing = {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(themePackName(s.themePack, s.customThemePacks), style = DshType.xs13, color = c.labelSecondary, maxLines = 1)
            DIcon(R.drawable.dsw_chevron_right_outline, size = 14.dp, tint = c.labelTertiary)
        }
    })
    if (open) ThemePackDialog(vm, s.themePack, s.customThemePacks, onDismiss = { open = false })
}

@Composable
@OptIn(ExperimentalLayoutApi::class)
private fun ThemePackDialog(vm: SettingsViewModel, selectedId: String, custom: List<CustomThemePack>, onDismiss: () -> Unit) {
    val c = Dsh.colors
    var editing by remember { mutableStateOf<CustomThemePack?>(null) }
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var accentText by remember { mutableStateOf(ThemePacks.accentHex(ACCENT_SEEDS.first())) }
    var invalid by remember { mutableStateOf(false) }
    val inEditor = creating || editing != null
    val accent = ThemePacks.parseAccent(accentText)
    val valid = name.isNotBlank() && accent != null

    fun startEditor(pack: CustomThemePack?) {
        editing = pack
        creating = pack == null
        name = pack?.name.orEmpty()
        accentText = ThemePacks.accentHex(pack?.accent ?: ACCENT_SEEDS.first())
        invalid = false
    }

    DDialog(
        onDismiss = onDismiss,
        title = stringResource(if (inEditor) R.string.theme_pack_edit else R.string.theme_pack),
        buttons = {
            if (inEditor) {
                DButton(stringResource(R.string.cancel), { editing = null; creating = false; invalid = false }, variant = BtnVariant.Outline)
                DButton(stringResource(R.string.save), {
                    val a = ThemePacks.parseAccent(accentText)
                    if (name.isBlank() || a == null) invalid = true
                    else {
                        val pack = CustomThemePack(editing?.id ?: ThemePacks.nextCustomId(custom), name.trim(), a)
                        val updated = if (editing != null) custom.map { if (it.id == pack.id) pack else it } else custom + pack
                        vm.setCustomThemePacks(updated)
                        if (editing == null || selectedId == pack.id) vm.setThemePack(pack.id)
                        onDismiss()
                    }
                })
            } else DButton(stringResource(R.string.close), onDismiss, variant = BtnVariant.Outline)
        },
    ) {
        if (inEditor) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.theme_pack_name), style = DshType.xs13m, color = c.labelSecondary)
                DInput(name, { name = it; invalid = false }, placeholder = stringResource(R.string.theme_pack_name))
                Text(stringResource(R.string.theme_pack_accent), style = DshType.xs13m, color = c.labelSecondary)
                DInput(accentText, { accentText = it.uppercase().take(7); invalid = false },
                    placeholder = "#3F6FE0", singleLine = true)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ACCENT_SEEDS.forEach { seed ->
                        val on = accent == seed
                        Box(Modifier.size(30.dp).clip(CircleShape).background(if (on) c.labelPrimary else Color.Transparent)
                            .pressable({ accentText = ThemePacks.accentHex(seed); invalid = false }, CircleShape),
                            contentAlignment = Alignment.Center) {
                            Box(Modifier.size(if (on) 24.dp else 30.dp).clip(CircleShape).background(Color((0xFF000000L or seed).toInt())))
                        }
                    }
                }
                if (invalid) Text(stringResource(R.string.theme_pack_invalid), style = DshType.xxs12, color = c.error)
                PackDots(ThemePacks.custom(CustomThemePack("preview", "preview", accent ?: ACCENT_SEEDS.first())))
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                ThemePacks.builtIns().forEach { pack ->
                    PackChoiceRow(
                        name = builtInPackName(pack.id),
                        preview = pack, selected = selectedId == pack.id,
                        onClick = { vm.setThemePack(pack.id); onDismiss() },
                    )
                }
                if (custom.isNotEmpty()) {
                    HDivider(Modifier.padding(vertical = 6.dp))
                    custom.forEach { spec ->
                        PackChoiceRow(
                            name = spec.name, preview = ThemePacks.custom(spec), selected = selectedId == spec.id,
                            onClick = { vm.setThemePack(spec.id); onDismiss() },
                            trailing = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconBtn(R.drawable.dsw_edit_outline, { startEditor(spec) }, size = 36.dp, iconSize = 14.dp,
                                        contentDescription = stringResource(R.string.theme_pack_edit))
                                    IconBtn(R.drawable.dsw_trash_outline, {
                                        vm.setCustomThemePacks(custom.filterNot { it.id == spec.id })
                                        if (selectedId == spec.id) vm.setThemePack(ThemePacks.MINIMAL)
                                    }, size = 36.dp, iconSize = 14.dp, contentDescription = stringResource(R.string.delete))
                                }
                            },
                        )
                    }
                } else Text(stringResource(R.string.theme_pack_empty), Modifier.padding(vertical = 6.dp), style = DshType.xxs12, color = c.labelTertiary)
                HDivider(Modifier.padding(vertical = 6.dp))
                PackChoiceRow(
                    name = stringResource(R.string.theme_pack_new), preview = null, selected = false,
                    onClick = { startEditor(null) },
                    leading = { DIcon(R.drawable.dsw_plus_outline, size = 16.dp, tint = c.labelSecondary) },
                )
            }
        }
    }
}

@Composable
private fun PackChoiceRow(
    name: String,
    preview: ThemePack?,
    selected: Boolean,
    onClick: () -> Unit,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    val c = Dsh.colors
    Row(
        Modifier.fillMaxWidth().heightIn(min = 48.dp).pressable(onClick, Radius.md).padding(horizontal = 4.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        when {
            leading != null -> leading()
            preview != null -> PackDots(preview)
        }
        Text(name, Modifier.weight(1f), style = DshType.s14m, color = c.labelPrimary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        trailing?.invoke()
        if (selected) DIcon(R.drawable.dsw_check_outline, size = 16.dp, tint = c.labelPrimary)
    }
}

/** Dual light/dark four-dot preview (surface · accent · success · warn) for a theme pack. */
@Composable
private fun PackDots(pack: ThemePack) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        listOf(pack.light, pack.dark).forEach { p ->
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).clip(CircleShape).background(p.bgBase).border(Hairline, p.borderL4, CircleShape))
                Box(Modifier.size(9.dp).clip(CircleShape).background(p.business))
                Box(Modifier.size(9.dp).clip(CircleShape).background(p.success))
                Box(Modifier.size(9.dp).clip(CircleShape).background(p.warn))
            }
        }
    }
}
