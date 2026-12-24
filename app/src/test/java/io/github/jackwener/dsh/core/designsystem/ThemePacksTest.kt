package io.github.jackwener.dsh.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure checks for the theme pack framework (no Compose runtime needed). */
class ThemePacksTest {
    @Test fun `default and unknown packs fall back to Minimal while Classic stays intact`() {
        assertEquals(ThemePacks.MINIMAL, ThemePacks.resolve(ThemePacks.DEFAULT_ID, emptyList()).id)
        assertEquals(ThemePacks.MINIMAL, ThemePacks.resolve("missing", emptyList()).id)
        assertEquals(ThemePacks.CLASSIC, ThemePacks.resolve(ThemePacks.CLASSIC, emptyList()).id)
        assertEquals(MinimalLight, ThemePacks.resolve(null, emptyList()).light)
    }

    @Test fun `custom pack keeps the Minimal neutrals and replaces the accent in both modes`() {
        val spec = CustomThemePack("custom-1", "Mine", 0x2F9E68L)
        val pack = ThemePacks.resolve("custom-1", listOf(spec))
        val accent = Color((0xFF000000L or 0x2F9E68L).toInt())
        assertEquals(accent, pack.light.business)
        assertEquals(accent, pack.light.info)
        assertEquals(accent, pack.light.link)
        assertEquals(accent, pack.dark.business)
        assertEquals(MinimalLight.labelPrimary, pack.light.labelPrimary)
        assertEquals(MinimalDark.bgBase, pack.dark.bgBase)
        assertTrue(pack.light.bubble != MinimalLight.bubble)
        assertTrue(pack.dark.bubble != MinimalDark.bubble)
    }

    @Test fun `deleted custom pack falls back to Minimal`() {
        val removed = CustomThemePack("custom-1", "Mine", 0x2F9E68L)
        assertEquals(ThemePacks.MINIMAL, ThemePacks.resolve(removed.id, emptyList()).id)
    }

    @Test fun `custom packs are sanitized and capped`() {
        val clean = ThemePacks.sanitizeCustom(listOf(
            CustomThemePack("custom-1", "  One  ", 0x1FFFFFF),
            CustomThemePack("custom-1", "duplicate", 0),
            CustomThemePack("other", "ignored", 0),
            CustomThemePack("custom-2", "   ", 0),
        ))
        assertEquals(1, clean.size)
        assertEquals("One", clean[0].name)
        assertEquals(0xFFFFFFL, clean[0].accent)
    }

    @Test fun `accent parser accepts six hex digits with or without hash`() {
        assertEquals(0x3F6FE0L, ThemePacks.parseAccent("#3f6fe0"))
        assertEquals(0x3F6FE0L, ThemePacks.parseAccent("3F6FE0"))
        assertEquals(null, ThemePacks.parseAccent("nope"))
        assertEquals(null, ThemePacks.parseAccent("#12345"))
        assertEquals("#3F6FE0", ThemePacks.accentHex(0x3F6FE0))
    }

    @Test fun `next custom id skips ids already in use`() {
        val used = listOf(CustomThemePack("custom-1", "a", 0), CustomThemePack("custom-2", "b", 0))
        assertEquals("custom-3", ThemePacks.nextCustomId(used))
    }

    @Test fun `readable ink reaches contrast on tinted backgrounds`() {
        // Classic green on its pale container is too light; the helper must darken it.
        val bg = LightDsh.successTertiary
        val ink = ThemePacks.readableOn(bg, LightDsh.success)
        assertTrue(contrast(ink, bg) >= 4.5f)
        // Accent glyphs pick dark ink on a light accent and light ink on a dark accent.
        assertEquals(Color(0xFF14171C), ThemePacks.onAccent(Color(0xFFB7C8FE)))
        assertEquals(Color.White, ThemePacks.onAccent(Color(0xFF3F6FE0)))
    }

    @Test fun `four curated palettes resolve in both modes with readable glow ink`() {
        val ids = listOf(ThemePacks.INK, ThemePacks.DUSK, ThemePacks.WARM, ThemePacks.BORDERLESS)
        assertEquals(6, ThemePacks.builtIns().size)
        ids.forEach { id ->
            val pack = ThemePacks.resolve(id, emptyList())
            assertEquals(id, pack.id)
            assertTrue(!pack.light.isDark && pack.dark.isDark)
            // Both modes provide a luminous primary glow with readable foreground ink.
            assertTrue(contrast(ThemePacks.onAccent(pack.light.glow), pack.light.glow) >= 4.5f)
            assertTrue(contrast(ThemePacks.onAccent(pack.dark.glow), pack.dark.glow) >= 4.5f)
            assertTrue(pack.light.labelPrimary != pack.light.bgBase)
            assertTrue(pack.dark.labelPrimary != pack.dark.bgBase)
        }
    }

    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance(); val lb = b.luminance()
        return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
    }
}
