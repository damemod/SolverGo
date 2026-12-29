package io.github.jackwener.dsh.feature.settings

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.Image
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.core.designsystem.BtnVariant
import io.github.jackwener.dsh.core.designsystem.BtnSize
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
import io.github.jackwener.dsh.core.designsystem.Segmented
import io.github.jackwener.dsh.core.designsystem.ThemePack
import io.github.jackwener.dsh.core.designsystem.ThemePacks
import io.github.jackwener.dsh.core.designsystem.copyText
import io.github.jackwener.dsh.core.designsystem.pressable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.io.ByteArrayOutputStream

/** Swatch seeds for a custom pack: calm, slightly muted hues that sit well with the Minimal neutrals. */
private val ACCENT_SEEDS = listOf(0x3F6FE0L, 0x2F9E68L, 0x4B8FA8L, 0x9B6BD6L, 0xB56A1BL, 0xC26A4AL, 0xC94F7CL, 0x5B6470L)

private data class ColorFieldSpec(val key: String, val labelRes: Int, val fallback: Color)

/** Editable colors on top of the accent seed; rail line/dot drive the single left-edge O line. */
private val COLOR_FIELDS = listOf(
    ColorFieldSpec("railLine", R.string.theme_pack_rail_line, ThemePacks.Minimal.light.railLine),
    ColorFieldSpec("railDot", R.string.theme_pack_rail_dot, ThemePacks.Minimal.light.railDot),
    ColorFieldSpec("surface", R.string.theme_pack_surface, ThemePacks.Minimal.light.bgBase),
    ColorFieldSpec("panel", R.string.theme_pack_panel, ThemePacks.Minimal.light.bgLayer2),
    ColorFieldSpec("input", R.string.theme_pack_input, ThemePacks.Minimal.light.inputMajor),
    ColorFieldSpec("text", R.string.theme_pack_text, ThemePacks.Minimal.light.labelPrimary),
    ColorFieldSpec("bubble", R.string.theme_pack_bubble, ThemePacks.Minimal.light.bubble),
    ColorFieldSpec("border", R.string.theme_pack_border, ThemePacks.Minimal.light.borderL4),
    ColorFieldSpec("success", R.string.theme_pack_success, ThemePacks.Minimal.light.success),
    ColorFieldSpec("warn", R.string.theme_pack_warn, ThemePacks.Minimal.light.warn),
    ColorFieldSpec("error", R.string.theme_pack_error, ThemePacks.Minimal.light.error),
)

private fun specColor(spec: CustomThemePack?, key: String): Long? = when (key) {
    "railLine" -> spec?.railLine
    "railDot" -> spec?.railDot
    "surface" -> spec?.surface
    "panel" -> spec?.panel
    "input" -> spec?.input
    "text" -> spec?.text
    "bubble" -> spec?.bubble
    "border" -> spec?.border
    "success" -> spec?.success
    "warn" -> spec?.warn
    "error" -> spec?.error
    else -> null
}

private fun specOf(
    id: String,
    name: String,
    accent: Long,
    colors: Map<String, Long?>,
): CustomThemePack = CustomThemePack(
    id = id, name = name, accent = accent,
    surface = colors["surface"], panel = colors["panel"], input = colors["input"],
    text = colors["text"], bubble = colors["bubble"],
    border = colors["border"], railLine = colors["railLine"], railDot = colors["railDot"],
    success = colors["success"], warn = colors["warn"], error = colors["error"],
)

private const val MAX_BG_DIM = 1600

/** Copies a picked image into the app-private theme_bg dir, downscaled to a phone-friendly bitmap. */
private fun saveThemeBackground(context: Context, uri: Uri, id: String): String? = runCatching {
    val dir = File(context.filesDir, "theme_bg").apply { mkdirs() }
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > MAX_BG_DIM) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    val bitmap = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return@runCatching null
    val name = "$id-${System.currentTimeMillis()}.jpg"
    FileOutputStream(File(dir, name)).use { out -> bitmap.compress(android.graphics.Bitmap.CompressFormat.JPEG, 86, out) }
    bitmap.recycle()
    name
}.getOrNull()

private fun deleteThemeBackground(context: Context, name: String?) {
    if (name.isNullOrBlank()) return
    runCatching { File(File(context.filesDir, "theme_bg"), name).delete() }
}

private fun deleteThemeBackgroundsForPack(context: Context, packId: String) {
    val dir = File(context.filesDir, "theme_bg")
    dir.listFiles()?.filter { it.name.startsWith("$packId-") }?.forEach { runCatching { it.delete() } }
}

private const val MAX_IMPORTED_BG_BYTES = 4 * 1024 * 1024
/** Leave room for the pack JSON around the base64 backdrops inside [ThemePacks.MAX_EXPORT_CHARS]. */
private const val MAX_EXPORTED_BG_CHARS = ThemePacks.MAX_EXPORT_CHARS - 1_000_000

private fun readBounded(input: InputStream, max: Int): ByteArray? {
    val out = ByteArrayOutputStream()
    val buf = ByteArray(8 * 1024)
    var total = 0
    while (true) {
        val n = input.read(buf)
        if (n < 0) break
        total += n
        if (total > max) return null
        out.write(buf, 0, n)
    }
    return out.toByteArray()
}

/** Reads each pack's backdrop image as base64 for the portable export document. */
private fun collectBackgrounds(context: Context, packs: List<CustomThemePack>): Map<String, String> {
    val dir = File(context.filesDir, "theme_bg")
    val out = mutableMapOf<String, String>()
    var used = 0
    for (p in packs) {
        val name = p.background ?: continue
        if (name in out) continue
        val file = File(dir, name)
        if (file.isFile && file.length() in 1..MAX_IMPORTED_BG_BYTES) {
            runCatching { Base64.encodeToString(file.readBytes(), Base64.NO_WRAP) }.getOrNull()?.let { b64 ->
                if (used + b64.length <= MAX_EXPORTED_BG_CHARS) {
                    out[name] = b64
                    used += b64.length
                }
            }
        }
    }
    return out
}

/** Decodes a base64 backdrop from an import into the app-private theme_bg dir. */
private fun saveImportedBackground(context: Context, packId: String, base64: String): String? = runCatching {
    val bytes = Base64.decode(base64, Base64.DEFAULT)
    if (bytes.isEmpty() || bytes.size > MAX_IMPORTED_BG_BYTES) return@runCatching null
    val dir = File(context.filesDir, "theme_bg").apply { mkdirs() }
    val name = "$packId-${System.currentTimeMillis()}.jpg"
    File(dir, name).writeBytes(bytes)
    name
}.getOrNull()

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
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var editing by remember { mutableStateOf<CustomThemePack?>(null) }
    var creating by remember { mutableStateOf(false) }
    var name by remember { mutableStateOf("") }
    var accentText by remember { mutableStateOf(ThemePacks.accentHex(ACCENT_SEEDS.first())) }
    var colorTexts by remember { mutableStateOf(emptyMap<String, String>()) }
    var background by remember { mutableStateOf<String?>(null) }
    var backgroundDim by remember { mutableStateOf(0.55f) }
    var oldBackground by remember { mutableStateOf<String?>(null) }
    var backgroundBusy by remember { mutableStateOf(false) }
    var invalid by remember { mutableStateOf(false) }
    var exportPayload by remember { mutableStateOf<String?>(null) }
    var exportBusy by remember { mutableStateOf(false) }
    var importText by remember { mutableStateOf("") }
    var importOpen by remember { mutableStateOf(false) }
    var importError by remember { mutableStateOf(false) }
    val inEditor = creating || editing != null
    val accent = ThemePacks.parseAccent(accentText)
    val valid = name.isNotBlank() && accent != null

    fun parsedColors(): Map<String, Long?>? {
        val out = mutableMapOf<String, Long?>()
        for (f in COLOR_FIELDS) {
            val raw = colorTexts[f.key].orEmpty().trim()
            if (raw.isEmpty()) { out[f.key] = null; continue }
            out[f.key] = ThemePacks.parseAccent(raw) ?: return null
        }
        return out
    }

    fun startEditor(pack: CustomThemePack?) {
        editing = pack
        creating = pack == null
        name = pack?.name.orEmpty()
        accentText = ThemePacks.accentHex(pack?.accent ?: ACCENT_SEEDS.first())
        colorTexts = COLOR_FIELDS.associate { f -> f.key to specColor(pack, f.key)?.let(ThemePacks::accentHex).orEmpty() }
        background = pack?.background
        backgroundDim = pack?.backgroundDim ?: 0.55f
        oldBackground = pack?.background
        backgroundBusy = false
        invalid = false
    }

    val pickBackground = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) {
            val id = editing?.id ?: ThemePacks.nextCustomId(custom)
            backgroundBusy = true
            scope.launch {
                val saved = withContext(Dispatchers.IO) { saveThemeBackground(context, uri, id) }
                backgroundBusy = false
                if (saved == null) invalid = true else {
                    oldBackground?.takeIf { it != saved }?.let { deleteThemeBackground(context, it) }
                    background = saved
                }
            }
        }
    }

    val pickImportFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            scope.launch {
                val raw = withContext(Dispatchers.IO) {
                    runCatching {
                        context.contentResolver.openInputStream(uri)?.use { input ->
                            readBounded(input, ThemePacks.MAX_EXPORT_CHARS)
                        }
                    }.getOrNull()
                }
                if (raw == null) importError = true
                else { importText = raw.toString(Charsets.UTF_8); importError = false }
            }
        }
    }

    DDialog(
        onDismiss = onDismiss,
        title = stringResource(if (inEditor) R.string.theme_pack_edit else R.string.theme_pack),
        buttons = {
            if (inEditor) {
                DButton(stringResource(R.string.cancel), {
                    if (creating && background != null) deleteThemeBackground(context, background)
                    editing = null; creating = false; invalid = false
                }, variant = BtnVariant.Outline)
                DButton(stringResource(R.string.save), {
                    val a = ThemePacks.parseAccent(accentText)
                    val colors = parsedColors()
                    if (name.isBlank() || a == null || colors == null) invalid = true
                    else {
                        val base = specOf(editing?.id ?: ThemePacks.nextCustomId(custom), name.trim(), a, colors)
                        val pack = base.copy(background = background, backgroundDim = backgroundDim)
                        val updated = if (editing != null) custom.map { if (it.id == pack.id) pack else it } else custom + pack
                        vm.setCustomThemePacks(updated)
                        if (editing == null || selectedId == pack.id) vm.setThemePack(pack.id)
                        oldBackground?.takeIf { it != background }?.let { deleteThemeBackground(context, it) }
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
                val draftSpec = ThemePacks.parseAccent(accentText)?.let { a ->
                    parsedColors()?.let { cols -> specOf(editing?.id.orEmpty(), name, a, cols) }
                }
                val contrastIssues = draftSpec?.let(ThemePacks::contrastIssues).orEmpty()
                if (contrastIssues.isNotEmpty()) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(stringResource(R.string.theme_pack_contrast_warn, contrastIssues.joinToString(" · ")),
                            style = DshType.xxs12, color = c.warn, modifier = Modifier.weight(1f))
                        if (draftSpec != null) DButton(stringResource(R.string.theme_pack_contrast_fix), {
                            val fixed = ThemePacks.readableContrastFix(draftSpec)
                            accentText = ThemePacks.accentHex(fixed.accent)
                            val before = parsedColors().orEmpty()
                            colorTexts = colorTexts + listOf("text", "success", "warn", "error", "railDot").mapNotNull { key ->
                                val after = specColor(fixed, key)
                                if (after != null && after != before[key]) key to ThemePacks.accentHex(after) else null
                            }
                        }, size = BtnSize.Sm, variant = BtnVariant.Outline)
                    }
                }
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
                Text(stringResource(R.string.theme_pack_colors), style = DshType.xs13m, color = c.labelSecondary)
                COLOR_FIELDS.forEach { f ->
                    ColorField(stringResource(f.labelRes), colorTexts[f.key].orEmpty(), f.fallback) { v ->
                        colorTexts = colorTexts + (f.key to v.uppercase().take(7)); invalid = false
                    }
                }
                Text(stringResource(R.string.theme_pack_background), style = DshType.xs13m, color = c.labelSecondary)
                BackgroundEditor(
                    background = background, dim = backgroundDim, busy = backgroundBusy,
                    onPick = {
                        pickBackground.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    },
                    onRemove = {
                        oldBackground = background
                        background = null
                    },
                    onDim = { backgroundDim = it },
                )
                if (invalid) Text(stringResource(R.string.theme_pack_invalid), style = DshType.xxs12, color = c.error)
                PackDots(ThemePacks.custom(
                    specOf("preview", "preview", accent ?: ACCENT_SEEDS.first(), parsedColors().orEmpty())
                        .copy(background = background, backgroundDim = backgroundDim)
                ))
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
                                        scope.launch { withContext(Dispatchers.IO) { deleteThemeBackgroundsForPack(context, spec.id) } }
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
                HDivider(Modifier.padding(vertical = 6.dp))
                PackChoiceRow(
                    name = stringResource(R.string.theme_pack_export), preview = null, selected = false,
                    onClick = {
                        if (!exportBusy) {
                            exportBusy = true
                            scope.launch {
                                val payload = withContext(Dispatchers.IO) {
                                    ThemePacks.exportJson(custom, collectBackgrounds(context, custom))
                                }
                                exportBusy = false
                                exportPayload = payload
                            }
                        }
                    },
                    leading = { DIcon(R.drawable.dsw_share_outline, size = 16.dp, tint = c.labelSecondary) },
                )
                PackChoiceRow(
                    name = stringResource(R.string.theme_pack_import), preview = null, selected = false,
                    onClick = { importText = ""; importError = false; importOpen = true },
                    leading = { DIcon(R.drawable.dsw_download_outline, size = 16.dp, tint = c.labelSecondary) },
                )
            }
        }
    }

    exportPayload?.let { payload ->
        DDialog(onDismiss = { exportPayload = null }, title = stringResource(R.string.theme_pack_export), buttons = {
            DButton(stringResource(R.string.close), { exportPayload = null }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.copy), {
                copyText(context, payload)
                android.widget.Toast.makeText(context, R.string.theme_pack_export_copied, android.widget.Toast.LENGTH_SHORT).show()
            }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.share), {
                runCatching {
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, payload)
                        putExtra(Intent.EXTRA_SUBJECT, context.getString(R.string.theme_pack_export))
                    }
                    context.startActivity(Intent.createChooser(send, context.getString(R.string.theme_pack_export)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            })
        }) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.theme_pack_export_hint), style = DshType.xs13, color = c.labelSecondary)
                Box(Modifier.fillMaxWidth().heightIn(max = 240.dp).clip(Radius.md).background(c.bgModule)
                    .border(Hairline, c.borderL2, Radius.md).verticalScroll(rememberScrollState()).padding(10.dp)) {
                    Text(payload, style = DshType.mono11, color = c.labelSecondary)
                }
            }
        }
    }

    if (importOpen) {
        DDialog(onDismiss = { importOpen = false }, title = stringResource(R.string.theme_pack_import), buttons = {
            DButton(stringResource(R.string.cancel), { importOpen = false }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.theme_pack_import_file), {
                runCatching { pickImportFile.launch(arrayOf("text/*", "application/json", "*/*")) }.onFailure { importError = true }
            }, variant = BtnVariant.Outline)
            DButton(stringResource(R.string.theme_pack_import_apply), {
                val raw = importText
                if (raw.isBlank()) { importError = true } else scope.launch {
                    val result = withContext(Dispatchers.IO) {
                        val parsed = ThemePacks.parseExport(raw) ?: return@withContext null
                        val used = custom.map { it.id }.toMutableSet()
                        val updated = custom.toMutableList()
                        var lastId: String? = null
                        for (pack in parsed.packs) {
                            if (updated.size >= 24) break
                            var id = pack.id
                            if (id in used) {
                                var n = 1
                                while ("${ThemePacks.CUSTOM_PREFIX}$n" in used) n++
                                id = "${ThemePacks.CUSTOM_PREFIX}$n"
                            }
                            val newBg = pack.background?.let { name ->
                                parsed.backgrounds[name]?.let { b64 -> saveImportedBackground(context, id, b64) }
                            }
                            updated += pack.copy(id = id, background = newBg)
                            used += id
                            lastId = id
                        }
                        lastId?.let { updated to it }
                    }
                    if (result == null) importError = true
                    else {
                        vm.setCustomThemePacks(result.first)
                        vm.setThemePack(result.second)
                        importOpen = false
                        onDismiss()
                    }
                }
            })
        }) {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.theme_pack_import_hint), style = DshType.xs13, color = c.labelSecondary)
                DInput(importText, { importText = it; importError = false }, Modifier.fillMaxWidth().heightIn(min = 120.dp),
                    placeholder = stringResource(R.string.theme_pack_import_placeholder), singleLine = false)
                if (importError) Text(stringResource(R.string.theme_pack_import_invalid), style = DshType.xxs12, color = c.error)
            }
        }
    }
}

@Composable
private fun ColorField(label: String, value: String, fallback: Color, onChange: (String) -> Unit) {
    val c = Dsh.colors
    val parsed = ThemePacks.parseAccent(value)
    val swatch = parsed?.let { Color((0xFF000000L or it).toInt()) } ?: fallback
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Box(Modifier.size(20.dp).clip(CircleShape).background(swatch).border(Hairline, c.borderL3, CircleShape))
        Text(label, Modifier.weight(1f), style = DshType.xs13m, color = c.labelSecondary, maxLines = 1)
        DInput(value, { onChange(it.trim().take(7)) }, Modifier.width(96.dp), minHeight = 36.dp,
            placeholder = ThemePacks.colorHex(fallback), singleLine = true)
    }
}

@Composable
private fun BackgroundEditor(
    background: String?,
    dim: Float,
    busy: Boolean,
    onPick: () -> Unit,
    onRemove: () -> Unit,
    onDim: (Float) -> Unit,
) {
    val c = Dsh.colors
    val context = LocalContext.current
    val image by produceState<ImageBitmap?>(initialValue = null, background) {
        value = if (background == null) null else withContext(Dispatchers.IO) {
            runCatching {
                BitmapFactory.decodeFile(File(File(context.filesDir, "theme_bg"), background).absolutePath)?.asImageBitmap()
            }.getOrNull()
        }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (background != null) {
            Box(Modifier.fillMaxWidth().height(96.dp).clip(Radius.md).border(Hairline, c.borderL2, Radius.md)) {
                val bmp = image
                if (bmp != null) Image(bmp, null, Modifier.fillMaxWidth().height(96.dp), contentScale = ContentScale.Crop)
                Box(Modifier.fillMaxWidth().height(96.dp).background(c.bgBase.copy(alpha = dim)))
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(stringResource(R.string.theme_pack_bg_dim), Modifier.weight(1f), style = DshType.xs13m, color = c.labelSecondary)
                Segmented(
                    listOf(
                        stringResource(R.string.theme_pack_bg_dim_light),
                        stringResource(R.string.theme_pack_bg_dim_mid),
                        stringResource(R.string.theme_pack_bg_dim_deep),
                    ),
                    when { dim < 0.45f -> 0; dim < 0.68f -> 1; else -> 2 },
                    { onDim(listOf(0.3f, 0.55f, 0.78f)[it]) },
                )
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DButton(
                stringResource(if (busy) R.string.theme_pack_bg_loading else R.string.theme_pack_bg_pick),
                onPick, variant = BtnVariant.Outline, enabled = !busy,
            )
            if (background != null) DButton(stringResource(R.string.theme_pack_bg_remove), onRemove, variant = BtnVariant.Ghost)
        }
        Text(stringResource(R.string.theme_pack_bg_hint), style = DshType.xxs12, color = c.labelTertiary)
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

/** Dual light/dark preview (surface · accent · success · warn · rail line · rail dot) for a theme pack. */
@Composable
private fun PackDots(pack: ThemePack) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        listOf(pack.light, pack.dark).forEach { p ->
            Row(horizontalArrangement = Arrangement.spacedBy(3.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(9.dp).clip(CircleShape).background(p.bgBase).border(Hairline, p.borderL4, CircleShape))
                Box(Modifier.size(9.dp).clip(CircleShape).background(p.business))
                Box(Modifier.size(9.dp).clip(CircleShape).background(p.success))
                Box(Modifier.size(9.dp).clip(CircleShape).background(p.warn))
                Box(Modifier.size(9.dp).clip(CircleShape).background(p.railLine))
                Box(Modifier.size(9.dp).clip(CircleShape).background(p.railDot))
            }
        }
    }
}
