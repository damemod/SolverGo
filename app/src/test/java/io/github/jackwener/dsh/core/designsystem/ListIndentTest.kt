package io.github.jackwener.dsh.core.designsystem

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ListIndentTest {
    @Test fun capsNestedListsAtTwoLevels() {
        val src = "- one\n  - two\n    - three\n      - four\n        1. deep"
        val capped = ListIndent.cap(src)
        assertEquals("- one\n  - two\n    - three\n    - four\n    1. deep", capped)
        assertTrue(ListIndent.maxListIndent(capped) <= ListIndent.MAX_LEVELS * 2)
        assertEquals("four", capped.lines()[3].trimStart().removePrefix("- "))
    }

    @Test fun keepsCodeAndProseUntouched() {
        val src = "    val x = 1\nplain text\n  > quote"
        assertEquals(src, ListIndent.cap(src))
        assertEquals(0, ListIndent.maxListIndent(src))
    }

    @Test fun adaptsToFourSpaceIndent() {
        val src = "- a\n    - b\n        - c\n            - d"
        assertEquals("- a\n    - b\n        - c\n        - d", ListIndent.cap(src))
    }
}
