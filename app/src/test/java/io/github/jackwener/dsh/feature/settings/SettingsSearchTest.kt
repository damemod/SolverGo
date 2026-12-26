package io.github.jackwener.dsh.feature.settings

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings search stays localised and drops empty groups instead of hiding the whole index. */
class SettingsSearchTest {
    @Test fun `matches case-insensitively and trims`() {
        assertTrue(SettingsSearch.matches("Memory", "  memory "))
        assertFalse(SettingsSearch.matches("Memory", "phone"))
        assertTrue(SettingsSearch.matches("隐私", ""))
    }

    @Test fun `filterGroups keeps only groups with hits`() {
        val groups = listOf(1 to listOf("General", "Model"), 2 to listOf("Privacy", "Phone"))
        val filtered = SettingsSearch.filterGroups(groups, { it }, "phone")
        assertEquals(listOf(2 to listOf("Phone")), filtered)
    }
}
