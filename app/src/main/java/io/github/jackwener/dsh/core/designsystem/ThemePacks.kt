package io.github.jackwener.dsh.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlin.math.roundToInt

/**
 * A user-defined theme pack: a name, an accent seed and optional 24-bit color overrides.
 * New fields are optional with null defaults, so packs saved before the richer editor still decode.
 */
@Serializable
data class CustomThemePack(
    val id: String,
    val name: String,
    val accent: Long,
    val surface: Long? = null,
    val panel: Long? = null,
    val input: Long? = null,
    val text: Long? = null,
    val bubble: Long? = null,
    val border: Long? = null,
    val railLine: Long? = null,
    val railDot: Long? = null,
    val success: Long? = null,
    val warn: Long? = null,
    val error: Long? = null,
    /** File name under the app-private theme_bg directory; null = solid background. */
    val background: String? = null,
    /** Scrim alpha over the background image (0..1); null = default. */
    val backgroundDim: Float? = null,
)

/** Portable export envelope: packs plus base64 JPEGs for their backdrop images. */
@Serializable
data class ThemePackExport(
    val version: Int = 1,
    val packs: List<CustomThemePack> = emptyList(),
    val backgrounds: Map<String, String> = emptyMap(),
)

/**
 * Theme pack framework. Built-in packs are complete light/dark token sets; a custom pack only stores
 * a name and an accent seed (persisted in DataStore as JSON), and its palette is derived from Minimal
 * so adding another pack or editing a color needs no schema change.
 */
data class ThemePack(
    val id: String,
    val light: DshColors,
    val dark: DshColors,
    val background: String? = null,
    val backgroundDim: Float = 0.55f,
)

object ThemePacks {
    const val MINIMAL = "minimal"
    const val CLASSIC = "classic"
    const val INK = "ink"
    const val DUSK = "dusk"
    const val WARM = "warm"
    const val BORDERLESS = "borderless"
    const val DEFAULT_ID = MINIMAL
    const val CUSTOM_PREFIX = "custom-"
    private const val MAX_CUSTOM = 24
    const val MAX_EXPORT_CHARS = 12_000_000
    private val exportJson = Json { ignoreUnknownKeys = true; encodeDefaults = false; prettyPrint = true }

    val Minimal = ThemePack(MINIMAL, MinimalLight, MinimalDark)
    val Classic = ThemePack(CLASSIC, LightDsh, DarkDsh)
    val Ink = ThemePack(INK, InkPaperLight, InkPaperDark)
    val Dusk = ThemePack(DUSK, DuskGlassLight, DuskGlassDark)
    val Warm = ThemePack(WARM, WarmPaperLight, WarmPaperDark)
    val Borderless = ThemePack(BORDERLESS, BorderlessLight, BorderlessDark)

    fun builtIns(): List<ThemePack> = listOf(Minimal, Ink, Dusk, Warm, Borderless, Classic)

    /** Unknown ids and deleted custom packs fall back to Minimal; Classic keeps the faithful DSH tokens. */
    fun resolve(id: String?, custom: List<CustomThemePack>): ThemePack {
        when (id) {
            CLASSIC -> return Classic
            INK -> return Ink
            DUSK -> return Dusk
            WARM -> return Warm
            BORDERLESS -> return Borderless
        }
        if (id != null && id.startsWith(CUSTOM_PREFIX)) {
            sanitizeCustom(custom).firstOrNull { it.id == id }?.let { return custom(it) }
        }
        return Minimal
    }

    fun custom(spec: CustomThemePack): ThemePack {
        return ThemePack(
            spec.id, withOverrides(MinimalLight, spec, false), withOverrides(MinimalDark, spec, true),
            background = spec.background?.takeIf { it.isNotBlank() },
            backgroundDim = (spec.backgroundDim ?: 0.55f).coerceIn(0.15f, 0.95f),
        )
    }

    private fun argb(raw: Long): Color = Color((0xFF000000L or (raw and 0xFFFFFF)).toInt())

    private fun withOverrides(base: DshColors, spec: CustomThemePack, dark: Boolean): DshColors {
        val accent = argb(spec.accent)
        var out = base
        spec.surface?.let { raw ->
            val surface = argb(raw)
            out = out.copy(
                bgBase = surface, bgLayer1 = surface, bgLayer2 = surface, bgLayer3 = surface,
                menuFill = lerp(surface, accent, if (dark) 0.08f else 0.04f),
            )
        }
        out = withAccent(out, accent, dark)
        spec.panel?.let { raw ->
            val panel = argb(raw)
            out = out.copy(
                bgLayer2 = panel, bgLayer3 = lerp(panel, out.labelPrimary, if (dark) 0.08f else 0.05f),
                sidebar = panel, sidebarActive = lerp(panel, accent, if (dark) 0.20f else 0.12f),
                menuFill = lerp(panel, accent, if (dark) 0.08f else 0.04f),
            )
        }
        spec.input?.let { raw ->
            val input = argb(raw)
            out = out.copy(
                inputMajor = input,
                selector = lerp(input, out.labelPrimary, if (dark) 0.06f else 0.04f),
                bgModule = lerp(input, out.labelPrimary, if (dark) 0.08f else 0.05f),
                hoverSolid = lerp(input, out.labelPrimary, if (dark) 0.10f else 0.06f),
            )
        }
        spec.text?.let { raw ->
            val ink = readableOn(out.bgBase, argb(raw))
            out = out.copy(
                labelPrimary = readableOn(out.bgBase, ink),
                labelSecondary = readableOn(out.bgBase, lerp(ink, out.bgBase, 0.28f)),
                labelTertiary = readableOn(out.bgBase, lerp(ink, out.bgBase, 0.48f)),
                labelCaption = readableOn(out.bgBase, lerp(ink, out.bgBase, 0.62f)),
            )
        }
        spec.bubble?.let { raw -> out = out.copy(bubble = argb(raw)) }
        spec.border?.let { raw ->
            val border = argb(raw)
            out = out.copy(
                borderL1 = border.copy(alpha = 0.35f), borderL2 = border.copy(alpha = 0.55f),
                borderL3 = border.copy(alpha = 0.75f), borderL4 = border,
            )
        }
        spec.railLine?.let { raw -> out = out.copy(railLine = argb(raw)) }
        spec.railDot?.let { raw -> out = out.copy(railDot = argb(raw)) }
        spec.success?.let { raw -> out = out.copy(success = argb(raw)) }
        spec.warn?.let { raw -> out = out.copy(warn = argb(raw), warnLabel = argb(raw)) }
        spec.error?.let { raw -> out = out.copy(error = argb(raw), errorSecondary = argb(raw)) }
        return out.copy(
            labelPrimary = readableOn(out.bgBase, out.labelPrimary),
            labelSecondary = readableOn(out.bgBase, out.labelSecondary),
            labelTertiary = readableOn(out.bgBase, out.labelTertiary),
            labelCaption = readableOn(out.bgBase, out.labelCaption),
        )
    }

    private fun withAccent(base: DshColors, accent: Color, dark: Boolean): DshColors = base.copy(
        business = accent,
        info = accent,
        link = accent,
        businessTertiary = lerp(base.bgBase, accent, if (dark) 0.24f else 0.13f),
        bubble = lerp(base.bgBase, accent, if (dark) 0.22f else 0.08f),
    )

    fun sanitizeCustom(list: List<CustomThemePack>): List<CustomThemePack> = list
        .filter { it.id.startsWith(CUSTOM_PREFIX) && it.id.length <= 80 && it.name.isNotBlank() && it.name.length <= 40 }
        .map { it.copy(name = it.name.trim(), accent = it.accent and 0xFFFFFF) }
        .map { it.copy(
            surface = it.surface?.and(0xFFFFFF), panel = it.panel?.and(0xFFFFFF), input = it.input?.and(0xFFFFFF),
            text = it.text?.and(0xFFFFFF),
            bubble = it.bubble?.and(0xFFFFFF), border = it.border?.and(0xFFFFFF),
            railLine = it.railLine?.and(0xFFFFFF), railDot = it.railDot?.and(0xFFFFFF),
            success = it.success?.and(0xFFFFFF), warn = it.warn?.and(0xFFFFFF),
            error = it.error?.and(0xFFFFFF),
            background = it.background?.takeIf { name -> name.isNotBlank() && !name.contains('/') && !name.contains('\\')
                && !name.contains("..") && name.length <= 80 },
            backgroundDim = it.backgroundDim?.coerceIn(0.15f, 0.95f),
        ) }
        .distinctBy { it.id }
        .take(MAX_CUSTOM)

    /** Serializes [packs] (sanitized) and optional base64 backdrop images to a portable JSON document. */
    fun exportJson(packs: List<CustomThemePack>, backgrounds: Map<String, String> = emptyMap()): String {
        val clean = sanitizeCustom(packs)
        val used = clean.mapNotNull { it.background }.toSet()
        val envelope = ThemePackExport(
            version = 1,
            packs = clean,
            backgrounds = backgrounds.filterKeys { it in used },
        )
        return exportJson.encodeToString(envelope)
    }

    /** Parses an exported document; null when malformed, unsupported or over the size cap. */
    fun parseExport(raw: String): ThemePackExport? {
        if (raw.length > MAX_EXPORT_CHARS) return null
        return runCatching {
            val parsed = exportJson.decodeFromString<ThemePackExport>(raw)
            if (parsed.version != 1 || parsed.packs.isEmpty()) return null
            parsed.copy(
                packs = sanitizeCustom(parsed.packs),
                backgrounds = parsed.backgrounds.filterKeys { name -> name.isNotBlank() && !name.contains('/')
                    && !name.contains('\\') && !name.contains("..") && name.length <= 80 }
                    .mapValues { it.value.takeIf { v -> v.length <= MAX_EXPORT_CHARS } ?: "" },
            )
        }.getOrNull()?.takeIf { it.packs.isNotEmpty() }
    }

    /** "RRGGBB" (with or without '#') → 24-bit color, else null. */
    fun parseAccent(raw: String): Long? {
        val s = raw.trim().removePrefix("#")
        if (s.length != 6) return null
        return s.toLongOrNull(16)?.and(0xFFFFFF)
    }

    fun accentHex(accent: Long): String = "#%06X".format(accent and 0xFFFFFF)

    fun colorHex(color: Color): String = "#%02X%02X%02X".format(
        (color.red * 255f).toInt().coerceIn(0, 255),
        (color.green * 255f).toInt().coerceIn(0, 255),
        (color.blue * 255f).toInt().coerceIn(0, 255),
    )

    /** First unused "custom-N" id. */
    fun nextCustomId(existing: List<CustomThemePack>): String {
        val used = existing.map { it.id }.toSet()
        var n = 1
        while ("$CUSTOM_PREFIX$n" in used) n++
        return "$CUSTOM_PREFIX$n"
    }

    /** Foreground that stays readable on [fill] (accent buttons, send/mic glyphs, Info buttons). */
    private val accentInk = java.util.concurrent.ConcurrentHashMap<Color, Color>()
    fun onAccent(fill: Color): Color = accentInk[fill] ?: (if (fill.luminance() > 0.25f) Color(0xFF14171C) else Color.White).also { accentInk[fill] = it }

    /** Keeps [preferred] when it reads on [fill], else moves it toward black/white until it does. */
    fun readableOn(fill: Color, preferred: Color): Color {
        val key = fill to preferred
        readableInk[key]?.let { return it }
        // Contrast is minimax-optimal at one of the pure extremes, not at the 0.5 luminance midpoint.
        val target = if (contrast(Color.Black, fill) >= contrast(Color.White, fill)) Color.Black else Color.White
        var ink = preferred
        var step = 0
        while (contrast(ink, fill) < 4.5f && step < 4) {
            ink = if (step == 3) target else lerp(ink, target, 0.25f)
            step++
        }
        return ink.also { readableInk[key] = it }
    }
    private val readableInk = java.util.concurrent.ConcurrentHashMap<Pair<Color, Color>, Color>()

    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance()
        val lb = b.luminance()
        return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
    }

    private fun colorLong(color: Color): Long =
        ((color.red * 255f).roundToInt().coerceIn(0, 255).toLong() shl 16) or
            ((color.green * 255f).roundToInt().coerceIn(0, 255).toLong() shl 8) or
            (color.blue * 255f).roundToInt().coerceIn(0, 255).toLong()

    /** Custom-theme keys whose contrast against their surface is below the legibility floor. */
    fun contrastIssues(spec: CustomThemePack): List<String> {
        val pack = custom(spec)
        val surface = spec.surface?.let(::argb) ?: MinimalLight.bgBase
        val darkSurface = spec.surface?.let(::argb) ?: MinimalDark.bgBase
        return buildList {
            val light = pack.light
            val dark = pack.dark
            val textRoles = listOf(
                "labelPrimary" to (light.labelPrimary to dark.labelPrimary),
                "labelSecondary" to (light.labelSecondary to dark.labelSecondary),
                "labelTertiary" to (light.labelTertiary to dark.labelTertiary),
                "labelCaption" to (light.labelCaption to dark.labelCaption),
                "warnLabel" to (light.warnLabel to dark.warnLabel),
                "link" to (light.link to dark.link),
            )
            textRoles.forEach { (name, pair) ->
                val (lightColor, darkColor) = pair
                if (contrast(lightColor, surface) < 4.5f || contrast(lightColor, light.bgLayer1) < 4.5f ||
                    contrast(lightColor, light.bgLayer2) < 4.5f ||
                    contrast(darkColor, darkSurface) < 4.5f || contrast(darkColor, dark.bgLayer1) < 4.5f ||
                    contrast(darkColor, dark.bgLayer2) < 4.5f) add(name)
            }
            listOf(
                "success" to (light.success to dark.success),
                "warn" to (light.warn to dark.warn),
                "error" to (light.error to dark.error),
            ).forEach { (name, pair) ->
                val (lightColor, darkColor) = pair
                if (contrast(lightColor, surface) < 3f || contrast(darkColor, darkSurface) < 3f) add(name)
            }
            if (contrast(argb(spec.accent), surface) < 3f) add("accent")
            if (spec.railDot != null && contrast(argb(spec.railDot), surface) < 3f) add("railDot")
            if (spec.railLine != null && contrast(argb(spec.railLine), darkSurface) < 1.6f) add("railLine")
        }
    }

    /** One-tap contrast repair: move low-contrast labels/status/accent ink until it reads on its surface. */
    fun readableContrastFix(spec: CustomThemePack): CustomThemePack {
        val surface = spec.surface?.let(::argb) ?: MinimalLight.bgBase
        val ink = if (surface.luminance() > 0.5f) 0x14171CL else 0xFFFFFFL
        val repair = { raw: Long, floor: Float ->
            val color = argb(raw)
            if (contrast(color, surface) >= floor) raw else colorLong(readableOn(surface, color))
        }
        return spec.copy(
            accent = if (contrast(argb(spec.accent), surface) < 3f) ink else spec.accent,
            text = spec.text?.let { repair(it, 4.5f) },
            success = spec.success?.let { repair(it, 4.5f) },
            warn = spec.warn?.let { repair(it, 4.5f) },
            error = spec.error?.let { repair(it, 4.5f) },
            railDot = spec.railDot?.let { repair(it, 3f) },
        )
    }
}
