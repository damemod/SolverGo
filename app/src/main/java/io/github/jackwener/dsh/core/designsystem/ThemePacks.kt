package io.github.jackwener.dsh.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import kotlinx.serialization.Serializable

/** A user-defined theme pack: a name and one accent seed, derived from the Minimal pack in both modes. */
@Serializable
data class CustomThemePack(val id: String, val name: String, val accent: Long)

/**
 * Theme pack framework. Built-in packs are complete light/dark token sets; a custom pack only stores
 * a name and an accent seed (persisted in DataStore as JSON), and its palette is derived from Minimal
 * so adding another pack or editing a color needs no schema change.
 */
data class ThemePack(val id: String, val light: DshColors, val dark: DshColors)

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
        val accent = Color((0xFF000000L or (spec.accent and 0xFFFFFF)).toInt())
        return ThemePack(spec.id, withAccent(MinimalLight, accent, false), withAccent(MinimalDark, accent, true))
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
        .distinctBy { it.id }
        .take(MAX_CUSTOM)

    /** "RRGGBB" (with or without '#') → 24-bit color, else null. */
    fun parseAccent(raw: String): Long? {
        val s = raw.trim().removePrefix("#")
        if (s.length != 6) return null
        return s.toLongOrNull(16)?.and(0xFFFFFF)
    }

    fun accentHex(accent: Long): String = "#%06X".format(accent and 0xFFFFFF)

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
        val target = if (fill.luminance() > 0.5f) Color.Black else Color.White
        var ink = preferred
        var step = 0
        while (contrast(ink, fill) < 4.5f && step < 4) {
            ink = lerp(ink, target, 0.25f)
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
}
