package io.github.jackwener.dsh.feature.extensions

import io.github.jackwener.dsh.core.extensions.ExtPlugin
import io.github.jackwener.dsh.core.extensions.LocalizedText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginTextTest {
    @Test fun stripsHiddenCharactersFromDisplayCopiesOnly() {
        val raw = "safe\u202Ename"
        assertEquals("safename", PluginText.clean(raw))
        assertTrue(PluginText.hasHidden(raw))
        assertFalse(PluginText.hasHidden("normal plugin"))
    }

    @Test fun detectsHiddenCharactersAcrossPluginMetadata() {
        val p = ExtPlugin(
            name = "p",
            title = LocalizedText(mapOf("zh" to "标题\u200B")),
            description = LocalizedText(mapOf("zh" to "desc")),
        )
        assertTrue(PluginText.hasHidden(p))
        assertEquals("标题", PluginText.clean(p.displayTitle))
    }
}
