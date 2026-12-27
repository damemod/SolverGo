package io.github.jackwener.dsh.core.data

import org.junit.Assert.assertEquals
import org.junit.Test

class MemoryReceiptsTest {
    @Test fun `parses current receipt metadata without values`() {
        val e = EventEntity("s1", -1, "app/memory",
            """{"keys":["ui.pref"],"count":3,"injected":1,"omitted":2,"tokens":42}""", 99L)
        val r = MemoryReceipts.parse(e)!!
        assertEquals(listOf("ui.pref"), r.keys)
        assertEquals(1, r.injected)
        assertEquals(2, r.omitted)
        assertEquals(42, r.tokens)
        assertEquals(0, r.expired)
    }

    @Test fun `expired entries are distinguished from budget omissions`() {
        val e = EventEntity("s1", -1, "app/memory",
            """{"keys":["ui.pref"],"count":3,"injected":1,"omitted":2,"expired":1,"tokens":42}""", 99L)
        val r = MemoryReceipts.parse(e)!!
        assertEquals(2, r.omitted)
        assertEquals(1, r.expired)
    }

    @Test fun `older receipts fall back to keys and count`() {
        val r = MemoryReceipts.parse(EventEntity("s1", -1, "app/memory", """{"keys":["a"],"count":4}""", 5L))!!
        assertEquals(1, r.injected)
        assertEquals(3, r.omitted)
        assertEquals(0, r.tokens)
    }
}
