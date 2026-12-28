package io.github.jackwener.dsh.core.session

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Rule provenance is a label only: the skill named here never takes part in an authorization decision. */
class SkillProvenanceTest {
    private fun event(type: String, vararg fields: Pair<String, String>, seq: Long = 0) = LoggedEvent(
        seq = seq, type = type, time = 0,
        data = JsonObject(fields.associate { (k, v) -> k to JsonPrimitive(v) }),
    )

    @Test fun `skill name comes from either argument spelling`() {
        assertEquals("release", SkillProvenance.skillName("""{"name":"release"}"""))
        assertEquals("release", SkillProvenance.skillName("""{"skill":" release "}"""))
        assertNull(SkillProvenance.skillName("""{"other":"x"}"""))
        assertNull(SkillProvenance.skillName("{broken"))
        assertNull(SkillProvenance.skillName(null))
    }

    @Test fun `the latest skill in this turn labels the rule and an earlier turn does not`() {
        val turn = listOf(
            event("user/message", "content" to "整理下载目录", seq = 1),
            event("tool/call", "name" to "skill", "arguments" to """{"name":"organize"}""", seq = 2),
            event("tool/call", "name" to "file_write", "arguments" to """{"path":"/a"}""", seq = 3),
        )
        assertEquals("organize", SkillProvenance.recent(turn))
        assertNull(SkillProvenance.recent(listOf(
            event("user/message", "content" to "x", seq = 1),
            event("tool/call", "name" to "skill", "arguments" to """{"name":"organize"}""", seq = 2),
            event("user/message", "content" to "new task", seq = 3),
        )))
    }
}
