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

    @Test fun `nested entries match by title or description`() {
        val entries = listOf(
            SettingsEntry(SettingsSection.General, 1, 2),
            SettingsEntry(SettingsSection.Privacy, 3, null),
        )
        val text = mapOf(1 to "字体大小", 2 to "调整界面文字", 3 to "隐私")
        val labelOf = { id: Int -> text[id] ?: "" }
        assertEquals(listOf(1), SettingsSearch.filterEntries(entries, labelOf, "调整").map { it.title })
        assertEquals(listOf(3), SettingsSearch.filterEntries(entries, labelOf, "隐私").map { it.title })
        assertEquals(entries, SettingsSearch.filterEntries(entries, labelOf, ""))
    }

    /** An entry can be found by extra localised keywords that are not part of its rendered text. */
    @Test fun `entries match extra keywords`() {
        val entries = listOf(SettingsEntry(SettingsSection.Agent, 1, 2, 3))
        val text = mapOf(1 to "能力与边界", 2 to "能做什么、哪些先问你", 3 to "能力,边界,审批,权限")
        val labelOf = { id: Int -> text[id] ?: "" }
        assertEquals(listOf(1), SettingsSearch.filterEntries(entries, labelOf, "审批").map { it.title })
        assertEquals(listOf(1), SettingsSearch.filterEntries(entries, labelOf, "边界").map { it.title })
        assertEquals(emptyList<Int>(), SettingsSearch.filterEntries(entries, labelOf, "字体").map { it.title })
    }

    /** New rows in the settings sections must be registered in the search index or declared informational. */
    @Test fun `settings screen row titles stay registered or informational`() {
        val src = java.io.File("src/main/java/io/github/jackwener/dsh/feature/settings/SettingsScreen.kt").readText()
        val titles = Regex("""SettingsRow\(\s*stringResource\(R\.string\.(\w+)\)""").findAll(src)
            .map { it.groupValues[1] }.toSet()
        val index = java.io.File("src/main/java/io/github/jackwener/dsh/feature/settings/SettingsEntries.kt").readText()
        val registered = Regex("""R\.string\.(\w+)""").findAll(index).map { it.groupValues[1] }.toSet()
        // Read-only status rows, not settings a user can search for.
        val informational = setOf(
            "control_ready", "diag_entry", "engine_compat", "engine_keep_alive", "engine_section_status",
            "ext_safe_mode_start", "full_cap_readiness", "set_engine_options", "set_storage_none",
            "storage_usage_measuring", "storage_usage_total", "usage_cache_hit", "usage_none",
        )
        val missing = (titles - registered - informational).sorted()
        assertTrue("unregistered settings rows: $missing", missing.isEmpty())
    }
}
