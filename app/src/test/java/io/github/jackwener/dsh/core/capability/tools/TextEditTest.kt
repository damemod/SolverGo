package io.github.jackwener.dsh.core.capability.tools

import org.junit.Assert.assertEquals
import org.junit.Test

class TextEditTest {
    @Test fun `replaces one exact occurrence and keeps surrounding text`() {
        assertEquals(
            EditOutcome.Replaced("alpha\nbeta\ngamma", 1),
            TextEdit.replaceExact("alpha\nold\ngamma", "old", "beta", all = false),
        )
    }

    @Test fun `repeated matches require all=true`() {
        assertEquals(EditOutcome.Ambiguous(2), TextEdit.replaceExact("a-a-a", "a", "b", all = false))
        assertEquals(EditOutcome.Replaced("b-b-b", 3), TextEdit.replaceExact("a-a-a", "a", "b", all = true))
    }

    @Test fun `missing match is reported without rewriting`() {
        assertEquals(EditOutcome.NotFound, TextEdit.replaceExact("hello", "world", "x", all = false))
    }

    @Test fun `empty replacement deletes the match and preserves CRLF`() {
        assertEquals(
            EditOutcome.Replaced("line1\r\nline3\r\n", 1),
            TextEdit.replaceExact("line1\r\nline2\r\nline3\r\n", "line2\r\n", "", all = false),
        )
    }

    @Test fun `matches do not overlap`() {
        assertEquals(EditOutcome.Ambiguous(2), TextEdit.replaceExact("aaaa", "aa", "x", all = false))
        assertEquals(EditOutcome.Replaced("xx", 2), TextEdit.replaceExact("aaaa", "aa", "x", all = true))
        assertEquals(EditOutcome.Replaced("xa", 1), TextEdit.replaceExact("aaa", "aa", "x", all = false))
    }
}
