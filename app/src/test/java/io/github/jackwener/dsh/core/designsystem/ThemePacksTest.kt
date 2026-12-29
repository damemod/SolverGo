package io.github.jackwener.dsh.core.designsystem

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import kotlinx.serialization.json.Json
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

    @Test fun `custom pack overrides rail and interface colors in both modes`() {
        val spec = CustomThemePack(
            "custom-1", "Rail", 0x3F6FE0,
            railLine = 0xAABBCC, railDot = 0x112233, surface = 0xF5F5F5,
            text = 0x333333, bubble = 0xE8E8E8, border = 0xCCCCCC,
            success = 0x22AA55, warn = 0xFFAA00, error = 0xDD3333,
        )
        val pack = ThemePacks.custom(spec)
        assertEquals(Color(0xFFAABBCC), pack.light.railLine)
        assertEquals(Color(0xFFAABBCC), pack.dark.railLine)
        assertEquals(Color(0xFF112233), pack.light.railDot)
        assertEquals(Color(0xFF112233), pack.dark.railDot)
        assertEquals(Color(0xFFF5F5F5), pack.light.bgBase)
        assertEquals(Color(0xFFE8E8E8), pack.dark.bubble)
        assertEquals(Color(0xFF22AA55), pack.light.success)
        assertEquals(Color(0xFFFFAA00), pack.dark.warn)
        assertEquals(Color(0xFFDD3333), pack.light.error)
        assertTrue(contrast(pack.light.labelPrimary, pack.light.bgBase) >= 4.5f)
    }

    @Test fun `optional colors are sanitized and old three-field packs still decode`() {
        val clean = ThemePacks.sanitizeCustom(listOf(
            CustomThemePack("custom-1", "X", 0x1FFFFFF, railLine = 0x1AABBCC, railDot = 0x1ABCDEF),
        ))
        assertEquals(0xAABBCCL, clean[0].railLine)
        assertEquals(0xABCDEFL, clean[0].railDot)
        val old = Json { ignoreUnknownKeys = true }.decodeFromString(
            kotlinx.serialization.builtins.ListSerializer(CustomThemePack.serializer()),
            """[{"id":"custom-1","name":"Old","accent":4157408}]""",
        )
        assertEquals(1, old.size)
        assertEquals(null, old[0].railLine)
        assertEquals(0x3F6FE0L, old[0].accent)
    }

    @Test fun `background image name is sanitized and carried into the theme pack`() {
        val clean = ThemePacks.sanitizeCustom(listOf(
            CustomThemePack("custom-1", "BG", 0x3F6FE0, background = "custom-1-123.jpg", backgroundDim = 0.4f),
            CustomThemePack("custom-2", "Bad", 0x3F6FE0, background = "../secret.jpg"),
        ))
        assertEquals("custom-1-123.jpg", clean[0].background)
        assertEquals(null, clean[1].background)
        val pack = ThemePacks.custom(clean[0])
        assertEquals("custom-1-123.jpg", pack.background)
        assertEquals(0.4f, pack.backgroundDim, 0.001f)
    }

    @Test fun `panel and input overrides apply and export import round-trips`() {
        val spec = CustomThemePack(
            "custom-1", "Full", 0x3F6FE0, surface = 0x101010, panel = 0x202020, input = 0x303030,
            background = "custom-1-1.jpg", backgroundDim = 0.6f,
        )
        val pack = ThemePacks.custom(spec)
        assertEquals(Color(0xFF101010), pack.dark.bgBase)
        assertEquals(Color(0xFF202020), pack.dark.bgLayer2)
        assertEquals(Color(0xFF202020), pack.dark.sidebar)
        assertEquals(Color(0xFF303030), pack.dark.inputMajor)
        val json = ThemePacks.exportJson(listOf(spec), mapOf("custom-1-1.jpg" to "QUJD"))
        val parsed = ThemePacks.parseExport(json)!!
        assertEquals(1, parsed.packs.size)
        assertEquals("custom-1-1.jpg", parsed.packs[0].background)
        assertEquals("QUJD", parsed.backgrounds["custom-1-1.jpg"])
        assertEquals(null, ThemePacks.parseExport("not json"))
        assertEquals(null, ThemePacks.parseExport("""{"version":9,"packs":[]}"""))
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

    @Test fun `built-in packs keep labels and status readable on their surfaces`() {
        ThemePacks.builtIns().forEach { pack ->
            listOf(pack.light to "light", pack.dark to "dark").forEach { (colors, mode) ->
                listOf(colors.bgBase, colors.bgLayer1, colors.bgLayer2).forEach { surface ->
                    listOf(
                        "labelPrimary" to colors.labelPrimary,
                        "labelSecondary" to colors.labelSecondary,
                        "labelTertiary" to colors.labelTertiary,
                        "labelCaption" to colors.labelCaption,
                        "warnLabel" to colors.warnLabel,
                        "link" to colors.link,
                    ).forEach { (name, foreground) ->
                        assertTrue(
                            "${pack.id}/$mode/$name on $surface",
                            contrast(foreground, surface) >= 4.5f,
                        )
                    }
                }
                listOf("success" to colors.success, "warn" to colors.warn, "error" to colors.error).forEach { (name, foreground) ->
                    assertTrue("${pack.id}/$mode/$name", contrast(foreground, colors.bgBase) >= 3f)
                }
            }
        }
    }

    @Test fun `custom contrast check and repair cover text and status roles`() {
        val spec = CustomThemePack(
            "custom-1", "Contrast", 0x3F6FE0, surface = 0xFFFFFF, panel = 0x111111,
            success = 0xFFFF00, warn = 0xFFFF00, error = 0xFFFF00,
        )
        val issues = ThemePacks.contrastIssues(spec)
        assertTrue(issues.contains("labelPrimary"))
        assertTrue(issues.contains("success"))
        assertTrue(issues.contains("warn"))
        assertTrue(issues.contains("error"))
        val fixed = ThemePacks.readableContrastFix(spec)
        val remaining = ThemePacks.contrastIssues(fixed)
        assertTrue(remaining.none { it == "success" || it == "warn" || it == "error" })
    }

    private fun contrast(a: Color, b: Color): Float {
        val la = a.luminance(); val lb = b.luminance()
        return (maxOf(la, lb) + 0.05f) / (minOf(la, lb) + 0.05f)
    }
}
