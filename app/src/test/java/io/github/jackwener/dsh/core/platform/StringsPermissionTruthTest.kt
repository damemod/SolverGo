package io.github.jackwener.dsh.core.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Permission truth (B02 P-A1-01..05/08): user-visible strings must never promise more than the
 * approval policy actually does. The old names ("完全权限" / "全量" / "全部自动批准" / "始终允许")
 * contradicted the real boundaries, so they are banned from every shipped locale; the truthful
 * names and the split confirm bodies must exist in zh/en/ru alike.
 */
class StringsPermissionTruthTest {
    private val res = File("src/main/res")

    private fun readStrings(dir: File): Map<String, String> {
        val factory = DocumentBuilderFactory.newInstance()
        val out = linkedMapOf<String, String>()
        val file = File(dir, "strings.xml")
        assertTrue("${file.path} missing", file.isFile)
        val doc = factory.newDocumentBuilder().parse(file)
        val nodes = doc.getElementsByTagName("string")
        for (i in 0 until nodes.length) {
            val el = nodes.item(i) as Element
            if (el.getAttribute("translatable") == "false") continue
            out[el.getAttribute("name")] = el.textContent ?: ""
        }
        return out
    }

    @Test fun `no false promise of unrestricted approval in any locale`() {
        val dirs = res.listFiles().orEmpty()
            .filter { it.isDirectory && (it.name == "values" || it.name.startsWith("values-")) && File(it, "strings.xml").exists() }
        assertTrue("expected at least the default values/ dir", dirs.isNotEmpty())
        // "全量" only as part of words like 全能力/全功能 is fine; the banned tokens are the
        // preset-name lies and the "always allow" promise of permanence.
        val banned = listOf("完全权限", "全部自动批准", "始终允许", "记住这次")
        val hits = dirs.flatMap { dir ->
            readStrings(dir).filter { (_, v) -> banned.any { it in v } }.map { "${dir.name}/${it.key}=${it.value}" }
        }
        assertEquals("user-visible strings must not promise unrestricted/permanent approval", emptyList<String>(), hits)
    }

    @Test fun `truthful names and split confirm bodies exist in all locales`() {
        val dirs = res.listFiles().orEmpty()
            .filter { it.isDirectory && (it.name == "values" || it.name.startsWith("values-")) && File(it, "strings.xml").exists() }
        for (dir in dirs) {
            val strings = readStrings(dir)
            // Preset name states the action strength, not an absolute promise.
            assertTrue("${dir.name}: preset_full", strings.getValue("preset_full").isNotBlank())
            // The two confirm bodies must be separate keys; the shared one is gone.
            assertTrue("${dir.name}: full_confirm_body_mode missing", strings.containsKey("full_confirm_body_mode"))
            assertTrue("${dir.name}: full_confirm_body_session missing", strings.containsKey("full_confirm_body_session"))
            assertFalse("${dir.name}: full_confirm_body must not be shared by both entries", strings.containsKey("full_confirm_body"))
            // The mode body must not claim the current task is affected; the session body must not
            // promise direct setting/file mutation.
            for (key in listOf("full_confirm_body_mode", "full_confirm_body_session")) {
                val body = strings.getValue(key)
                assertFalse("$key must not promise direct taps/settings edits", "直接点按" in body || "taps, changes settings" in body)
                assertFalse("$key must not say trust the current task", "信任当前任务" in body || "trust the current task" in body)
            }
            assertFalse("mode_default_desc must not claim all tools",
                strings.getValue("mode_default_desc").contains("所有工具") || strings.getValue("mode_default_desc").contains("every tool"))
            // Scope/limit truths: the always-allow button is conversation-scoped, ratification is
            // time-boxed, the intent note carries a real TTL placeholder, grants intent note too.
            assertTrue("approval_intent_note needs the TTL placeholder (%3\$d)",
                strings.getValue("approval_intent_note").contains("%3\$d"))
            assertTrue("grants_intent_note needs the TTL placeholder (%1\$d)",
                strings.getValue("grants_intent_note").contains("%1\$d"))
            assertTrue("approval_ratify_note missing", strings.containsKey("approval_ratify_note"))
        }
    }
}
