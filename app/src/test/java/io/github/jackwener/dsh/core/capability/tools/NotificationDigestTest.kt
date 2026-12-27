package io.github.jackwener.dsh.core.capability.tools

import io.github.jackwener.dsh.core.session.InputRedactor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Pure grouping, filtering and redaction invariants of the IM notification digest. */
class NotificationDigestTest {
    private val fmt = SimpleDateFormat("MM-dd HH:mm", Locale.US)
    private fun time(ms: Long) = fmt.format(Date(ms))
    private fun entry(pkg: String, title: String, text: String, postTime: Long) =
        DigestEntry(pkg, title, text, postTime)

    @Test fun `groups by package and conversation with latest time and count`() {
        val t1 = 1_700_000_000_000L
        val t2 = t1 + 60_000L
        val t3 = t2 + 60_000L
        val groups = digestGroups(listOf(
            entry("com.a", "Design", "first", t1),
            entry("com.a", "Design", "second", t2),
            entry("com.a", "Family", "hello", t3),
            entry("com.b", "Design", "other app", t2),
        ), blocked = emptySet(), labelOf = { mapOf("com.a" to "App A", "com.b" to "App B").getValue(it) })

        assertEquals(3, groups.size)
        assertEquals("App A", groups[0].appLabel)
        assertEquals("Family", groups[0].conversation)
        assertEquals(1, groups[0].count)
        assertEquals(time(t3), groups[0].latest)
        assertEquals("hello", groups[0].excerpt)
        val design = groups.first { it.packageName == "com.a" && it.conversation == "Design" }
        assertEquals(2, design.count)
        assertEquals(time(t2), design.latest)
        assertTrue(design.excerpt.contains("second | first"))
    }

    @Test fun `skips blocked packages and honors apps filter`() {
        val t = 1_700_000_000_000L
        val entries = listOf(
            entry("com.blocked", "Chat", "secret", t),
            entry("com.a", "Chat", "one", t),
            entry("com.b", "Chat", "two", t + 1),
        )
        val groups = digestGroups(entries, blocked = setOf("com.blocked"))
        assertEquals(listOf("com.b", "com.a"), groups.map { it.packageName })
        assertEquals(listOf("com.b"), digestGroups(entries, blocked = emptySet(), apps = setOf("com.b")).map { it.packageName })
        assertTrue(digestGroups(entries, blocked = setOf("com.blocked", "com.a", "com.b")).isEmpty())
    }

    @Test fun `limit bounds groups and defaults to twenty`() {
        val t = 1_700_000_000_000L
        val entries = (0 until 60).map { i -> entry("com.a", "Chat $i", "msg $i", t + i * 1000L) }
        assertEquals(20, digestGroups(entries, emptySet()).size)
        assertEquals(5, digestGroups(entries, emptySet(), limit = 5).size)
        assertEquals(50, digestGroups(entries, emptySet(), limit = 99).size)
        assertEquals(1, digestGroups(entries, emptySet(), limit = 0).size)
        assertTrue(digestGroups(entries, emptySet(), limit = 5).all { it.count == 1 })
    }

    @Test fun `redacts credentials in excerpts and conversation titles`() {
        val t = 1_700_000_000_000L
        val entries = listOf(
            entry("com.a", "Chat sk-proj-abcdefgh12345678",
                "api_key=sk-live-1234567890abc and Bearer eyJhbGciOiJIUzI1NiJ9.payload.sig", t),
            entry("com.a", "Ops", "password=\"hunter2\" ghp_abcdefghij1234567890XYZ", t + 1),
        )
        val groups = digestGroups(entries, emptySet())
        val all = groups.joinToString("\n") { "${it.conversation} ${it.excerpt}" }
        assertFalse(all.contains("sk-live-1234567890abc"))
        assertFalse(all.contains("hunter2"))
        assertFalse(all.contains("ghp_abcdefghij1234567890XYZ"))
        assertFalse(all.contains("eyJhbGciOiJIUzI1NiJ9"))
        assertTrue(all.contains(InputRedactor.MASK))
        assertTrue(all.contains("api_key=${InputRedactor.MASK}"))
    }

    @Test fun `excerpt stays bounded even for long message bursts`() {
        val t = 1_700_000_000_000L
        val entries = (0 until 20).map { i ->
            entry("com.a", "Chat", "message $i " + "x".repeat(300), t + i)
        }
        val g = digestGroups(entries, emptySet()).single()
        assertEquals(20, g.count)
        assertTrue(g.excerpt.length <= 180)
    }
}
