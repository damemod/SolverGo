package io.github.jackwener.dsh.core.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecurityChangeLogTest {
    @Test fun appendKeepsOnlyTheNewestBoundedEntries() {
        var entries = emptyList<SecurityChange>()
        repeat(SecurityChangeLog.MAX + 5) { i ->
            entries = SecurityChangeLog.append(entries, SecurityChange(i.toLong(), "k$i", "summary $i"))
        }
        assertEquals(SecurityChangeLog.MAX, entries.size)
        assertEquals("k5", entries.first().key)
        assertEquals("k${SecurityChangeLog.MAX + 4}", entries.last().key)
    }

    @Test fun malformedOrOldDataReadsAsEmpty() {
        assertEquals(emptyList<SecurityChange>(), SecurityChangeLog.parse(null))
        assertEquals(emptyList<SecurityChange>(), SecurityChangeLog.parse("not-json"))
        assertEquals(emptyList<SecurityChange>(), SecurityChangeLog.parse("{}"))
    }

    @Test fun roundTripAndSummaryNeverContainsRawPatterns() {
        val raw = "sk-secret 123456"
        val entry = SecurityChange(1L, "screenRedaction", SecurityChangeLog.count(2, "patterns"))
        val decoded = SecurityChangeLog.parse(SecurityChangeLog.encode(listOf(entry)))
        assertEquals(listOf(entry), decoded)
        assertFalse(decoded.single().summary.contains("sk-"))
        assertTrue(decoded.single().summary.contains("2 patterns"))
    }
}
