package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 长文本一次性文件化的高风险不变量：超过阈值才文件化；形成文件前必过既有脱敏；
 * 已附文件的路径行不进正文、原样保留。
 */
class LongTextAttachmentTest {
    private fun longText(prefix: String = "用户粘贴的长文") =
        prefix + "\n" + "正文内容".repeat(LongTextAttachment.MIN_CHARS / 4 + 10)

    @Test fun `short text and internal or command lines are not filed`() {
        assertFalse(LongTextAttachment.shouldFile("hello"))
        assertFalse(LongTextAttachment.shouldFile("[DSH] " + longText()))
        assertFalse(LongTextAttachment.shouldFile("/summarize " + longText()))
        assertTrue(LongTextAttachment.shouldFile(longText()))
    }

    @Test fun `credentials are redacted before the file is formed`() {
        val secret = "sk-proj-abcdefgh12345678"
        val body = longText("api_key=$secret")
        val redacted = LongTextAttachment.redactedContent(body)
        assertFalse("credential leaked into file content: $redacted", redacted.contains(secret))
        assertTrue(redacted.contains("api_key=<redacted>"))
        assertTrue("preview must not carry the credential", !LongTextAttachment.preview(redacted).contains(secret))
        assertEquals("api_key=<redacted>", LongTextAttachment.preview(redacted))
    }

    @Test fun `existing attachment lines are split out of the body`() {
        val prefix = "[附件已保存到 "
        val body = longText()
        val existing = prefix + "/home/attachments/report.pdf]"
        val (splitBody, trailing) = LongTextAttachment.split(body + "\n" + existing, prefix)
        assertEquals(body, splitBody)
        assertEquals(existing, trailing)
    }

    @Test fun `preview takes the first nonblank redacted line capped`() {
        assertEquals("", LongTextAttachment.preview("\n  \n"))
        val line = "摘要".repeat(100)
        assertEquals(line.take(LongTextAttachment.PREVIEW_CHARS), LongTextAttachment.preview("\n $line\nnext"))
    }
}
