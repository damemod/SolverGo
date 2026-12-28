package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 审批卡结构化语义映射：字段丰富度、解析失败标注与展示摘要稳定性。 */
class ApprovalIntentTest {
    private fun keys(tool: String, json: String) = ApprovalIntent.project(tool, json).fields.map { it.key }

    @Test fun `sms_send shows recipient and body separately`() {
        val intent = ApprovalIntent.project("sms_send", """{"to":"+8613800000000","body":"hello"}""")
        assertTrue(intent.confidence)
        assertEquals(listOf(ApprovalIntent.FieldKey.RECIPIENT, ApprovalIntent.FieldKey.CONTENT), intent.fields.map { it.key })
        assertEquals("+8613800000000", intent.fields[0].value)
    }

    @Test fun `settings and file writes show key value and path content`() {
        assertEquals(listOf(ApprovalIntent.FieldKey.KEY, ApprovalIntent.FieldKey.VALUE),
            keys("setting_put", """{"namespace":"system","key":"wifi_on","value":"1"}"""))
        assertEquals(listOf(ApprovalIntent.FieldKey.PATH, ApprovalIntent.FieldKey.CONTENT),
            keys("file_write", """{"path":"/sdcard/a.txt","content":"hi"}"""))
    }

    @Test fun `screen tap shows target and mode`() {
        assertEquals(listOf(ApprovalIntent.FieldKey.TARGET, ApprovalIntent.FieldKey.MODE),
            keys("screen_tap", """{"node":"e12","kind":"long"}"""))
    }

    @Test fun `unknown tool lists all scalar fields instead of only the first`() {
        val intent = ApprovalIntent.project("mcp__crm__update", """{"id":"42","stage":"won","amount":"999"}""")
        assertTrue(intent.confidence)
        assertEquals(3, intent.fields.size)
    }

    @Test fun `unparsable args are marked unconfident and digest is stable`() {
        assertFalse(ApprovalIntent.project("file_write", "{broken").confidence)
        val a = ApprovalIntent.project("sms_send", """{"to":"1","body":"x"}""")
        val b = ApprovalIntent.project("sms_send", """{"to":"1","body":"x"}""")
        assertEquals(a.digest(), b.digest())
    }

    @Test fun `no-argument call is confidently parsed and long content is marked truncated`() {
        val empty = ApprovalIntent.project("device_status", "{}")
        assertTrue("an empty object is a valid no-argument call", empty.confidence)
        assertTrue(empty.fields.isEmpty())
        val long = ApprovalIntent.project("file_write", """{"path":"/sdcard/a.txt","content":"${"x".repeat(300)}"}""")
        assertTrue(long.confidence)
        assertTrue("long projected content must be marked as not fully shown", long.truncated)
        assertFalse(ApprovalIntent.project("file_write", """{"path":"/sdcard/a.txt","content":"hi"}""").truncated)
    }

    @Test fun `single projection drives summary and digest changes with displayed semantics`() {
        val a = ApprovalIntent.project("sms_send", """{"to":"+8613800000000","body":"hello"}""")
        val b = ApprovalIntent.project("sms_send", """{"to":"+8613800000000","body":"bye"}""")
        assertEquals("+8613800000000 · hello", a.summary())
        assertFalse(a.digest() == b.digest())
        val binding = ApprovalIntent.binding(a, "args-digest", 123L)
        assertEquals(a.digest(), binding.displayedIntentDigest)
        assertEquals("args-digest", binding.dispatchedArgsDigest)
        assertEquals(123L, binding.bindingTimestamp)
    }

    @Test fun `notification preview stays one sanitized bounded line`() {
        val sms = ApprovalIntent.project("sms_send", """{"to":"+8613800000000","body":"hello"}""")
        assertEquals("sms_send · +8613800000000 · hello", ApprovalIntent.notificationPreview(sms, "sms_send").text)
        assertFalse(ApprovalIntent.notificationPreview(sms, "sms_send").text.contains('\n'))
        assertFalse("a complete projection keeps the quick-answer preview usable", ApprovalIntent.notificationPreview(sms, "sms_send").truncated)
        val long = ApprovalIntent.project("file_write", """{"path":"/a","content":"${"x".repeat(300)}"}""")
        val preview = ApprovalIntent.notificationPreview(long, "file_write", max = 40)
        assertTrue(preview.text.length <= 40)
        assertTrue(preview.truncated)
        val unparsed = ApprovalIntent.project("x", "{broken")
        assertEquals("x", ApprovalIntent.notificationPreview(unparsed, "x").text)
        val cut = ApprovalIntent.project("adb_op", """{"op":"dumpsys","what":"x"}""").copy(truncated = true)
        assertTrue("a cut projection stays marked even when the rendered line fits", ApprovalIntent.notificationPreview(cut, "adb_op").truncated)
    }

    @Test fun `notification preview redacts credentials before display`() {
        val projected = ApprovalIntent.project("file_write", """{"path":"/a","content":"api_key=sk-abcdefgh1234"}""")
        val preview = ApprovalIntent.notificationPreview(projected, "file_write").text
        assertFalse("credential must never enter the approval notification", preview.contains("sk-abcdefgh1234"))
        assertTrue(preview.contains(InputRedactor.MASK))
    }
}
