package io.github.jackwener.dsh.feature.settings

import io.github.jackwener.dsh.R
import io.github.jackwener.dsh.nav.EngineRoute
import io.github.jackwener.dsh.nav.EngineTabs
import io.github.jackwener.dsh.nav.SectionRoute
import io.github.jackwener.dsh.nav.SettingsRoute
import io.github.jackwener.dsh.nav.settingsRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v0.3 信息架构（B01 整合返工）：设置索引只有一个能力入口，Agent/Control 是它的下钻页，引擎页不进索引；
 * 旧 Phone 深链/搜索全部落到引擎页的权限 tab，无死路由、不静默回索引。
 */
class SettingsArchitectureTest {

    @Test fun `index groups keep exactly one capability entry`() {
        val groups = indexGroups()
        assertEquals(listOf(SettingsSection.Capability, SettingsSection.Privacy),
            groups.first { it.first == R.string.settings_group_device }.second)
        val flat = groups.flatMap { it.second }
        assertTrue(SettingsSection.Capability in flat)
        assertFalse("Agent is a B01 drill-down, not an index row", SettingsSection.Agent in flat)
        assertFalse("Control is a B01 drill-down, not an index row", SettingsSection.Control in flat)
        assertTrue("the phone page stays deleted", SettingsSection.entries.none { it.name == "Phone" })
    }

    @Test fun `b01 and home links land on the same capability section`() {
        assertEquals(SettingsSection.Capability, SettingsSection.of("Capability"))
        assertEquals(SectionRoute(SettingsSection.Capability), settingsRoute("Capability"))
        assertEquals(SettingsRoute, settingsRoute(null))
        assertEquals(SettingsRoute, settingsRoute(""))
    }

    @Test fun `legacy phone links land on the engine permissions tab`() {
        // EXTRA_SECTION / drawer / notifications / error rows: no dead route, never the settings index.
        assertEquals(EngineRoute(EngineTabs.PERMISSIONS), settingsRoute("Phone"))
        assertEquals(EngineRoute(EngineTabs.PERMISSIONS), settingsRoute("phone"))
    }

    @Test fun `engine route picks its start tab`() {
        assertEquals(1, engineTabIndex(EngineTabs.PERMISSIONS))
        assertEquals(0, engineTabIndex(null))
        assertEquals(0, engineTabIndex("junk"))
    }

    @Test fun `search keeps the fast paths after the phone page folded away`() {
        val perms = settingsEntries.filter { it.engineTab == EngineTabTarget.Permissions }
        // 手机权限 itself and every migrated row reach the permissions tab, one tap.
        assertTrue(perms.any { it.title == R.string.set_phone })
        assertEquals(setOf(R.string.granted, R.string.set_storage_access, R.string.set_storage_add, R.string.keep_alive),
            perms.filter { it.title != R.string.set_phone }.map { it.title }.toSet())
        perms.forEach { assertEquals(EngineRoute(EngineTabs.PERMISSIONS), it.target()) }
        // 引擎 reaches the engine tab; Agent / Control keywords still reach their sections.
        assertEquals(EngineRoute(), settingsEntries.first { it.engineTab == EngineTabTarget.Engine }.target())
        // B01-R1 P2-1: the result subtitle names the page, not the page's description sentence.
        assertEquals(R.string.engine_and_perms, settingsEntries.first { it.engineTab == EngineTabTarget.Engine }.label)
        assertEquals(SectionRoute(SettingsSection.Agent), settingsEntries.first { it.title == R.string.grp_files }.target())
        assertEquals(SectionRoute(SettingsSection.Control), settingsEntries.first { it.title == R.string.shz_group }.target())
    }

    /** B01-R1 P1-3 guard: guidance/ADB copy points at the live path in all three locales. */
    @Test fun `stale phone-permission path copy is gone from every locale`() {
        val paths = mapOf(
            "values" to "引擎与权限 → 权限与授权",
            "values-en" to "Engine &amp; permissions → Permissions &amp; access",
            "values-ru" to "Движок и разрешения → Разрешения и доступ",
        )
        for ((dir, path) in paths) {
            val strings = java.io.File("src/main/res/$dir/strings.xml").readText()
            for (key in listOf("shz_hint_missing", "shz_onb_later", "adb_pair_notif_done_offline", "adb_jit_alt")) {
                val line = strings.lineSequence().first { it.contains("\"$key\"") }
                assertTrue("$dir/$key must name the live path", line.contains(path))
                assertFalse("$dir/$key still names the deleted Phone page", line.contains("手机权限") || line.contains("Phone permission"))
            }
        }
    }

    /** runDoctor keeps only run-relevant rows: permission/channel/engine-state rows moved to their pages. */
    @Test fun `run doctor keeps only run relevant rows`() {
        val src = java.io.File("src/main/java/io/github/jackwener/dsh/feature/settings/SettingsViewModel.kt").readText()
        val body = src.substringAfter("fun runDoctor()").substringBefore("private suspend fun validateKey")
        for (gone in listOf("PermissionCatalog", "shellFixIntent", "agent_screen_doctor", "agentScreen.lastCreateError", "localAdb")) {
            assertFalse("runDoctor still lists $gone", body.contains(gone))
        }
        assertEquals("only model credential, storage and the ReliabilityDoctor engine checks stay",
            3, Regex("""checks \+=""").findAll(body).count())
        assertTrue(body.contains("ReliabilityDoctor.engineChecks"))
    }

    /** ReliabilityDoctor is split by home page: run conditions off the engine doctor, the exit row gone. */
    @Test fun `reliability doctor rows moved off the engine doctor`() {
        val src = java.io.File("src/main/java/io/github/jackwener/dsh/feature/settings/ReliabilityDoctor.kt").readText()
        assertFalse("the combined checks() must not come back", src.contains("suspend fun checks("))
        assertTrue(src.contains("fun engineChecks("))
        assertTrue(src.contains("fun runConditionChecks("))
        assertFalse(Regex("""DoctorCheck\(if \(zh\) "上次引擎异常退出"""").containsMatchIn(src))
    }
}
