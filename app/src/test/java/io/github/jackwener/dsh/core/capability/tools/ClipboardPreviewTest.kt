package io.github.jackwener.dsh.core.capability.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipboardPreviewTest {
    @Test fun `approval preview and copy never expose clipboard credentials`() {
        val raw = "token=ghp_abcdefghijklmnop"
        assertFalse(ClipboardPreview.preview(raw).contains("ghp_abcdefghijklmnop"))
        assertTrue(ClipboardPreview.preview(raw).contains("<redacted>"))
        assertTrue(ClipboardPreview.wasRedacted(raw))
        assertFalse(ClipboardPreview.preview("hello clipboard").contains("<redacted>"))
        assertEquals(2000, ClipboardPreview.preview("a".repeat(3000)).length)
    }
}
