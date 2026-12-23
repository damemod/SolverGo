package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * scope grants (工具 + 资源) — the invariants the acceptance list depends on:
 * same scope is not asked again, a different scope asks, a grant expires and can be revoked,
 * and a SAF-root revoke drops the path grants under that root.
 */
class ScopeGrantsTest {
    private var now = 1_000_000L
    private val grants = ScopeGrants(ttlMs = 60_000L, now = { now })

    private val pathScope = ScopeKey("file_write", "/sdcard/Download/**")

    @Test fun `a granted folder covers deeper child folders but not siblings`() {
        val root = "/storage/emulated/0"
        grants.grant("s", ScopeKey("file_write", "/storage/emulated/0/Project/**"))
        val nested = ScopeKey.derive("file_write", """{"path":"/storage/emulated/0/Project/sub/a.txt"}""", root)
        assertNotNull(grants.allows("s", nested))
        val sibling = ScopeKey.derive("file_write", """{"path":"/storage/emulated/0/Other/a.txt"}""", root)
        assertNull(grants.allows("s", sibling))
    }

    @Test fun `an expired narrower grant does not hide a still-valid parent folder grant`() {
        val root = "/storage/emulated/0"
        val child = ScopeKey.derive("file_write", """{"path":"$root/Project/sub/a.txt"}""", root)
        val parent = ScopeKey.derive("file_write", """{"path":"$root/Project/b.txt"}""", root)
        grants.grant("s", child)
        now += 30_000L
        grants.grant("s", parent)
        now += 30_001L
        assertNotNull(grants.allows("s", child))
    }

    @Test fun `writeScopes covers the granted folder and its children for write tools only`() {
        val scopes = ScopeKey.writeScopes("/storage/emulated/0/Project", "/storage/emulated/0")
        assertEquals(4, scopes.size)
        assertTrue(ScopeKey("file_write", "/storage/emulated/0/Project/**") in scopes)
        assertTrue(ScopeKey("archive_extract", "/storage/emulated/0/Project/**") in scopes)
        grants.grant("s", scopes.first())
        assertNotNull(grants.allows("s", scopes.first()))
        assertNull(grants.allows("s", ScopeKey("file_write", "/storage/emulated/0/Other/**")))
    }

    @Test fun `a grant covers the exact scope and not a sibling path or another tool`() {
        grants.grant("s", pathScope)
        assertNotNull(grants.allows("s", pathScope))
        assertNull(grants.allows("s", ScopeKey("file_write", "/sdcard/Documents/**")))
        assertNull(grants.allows("s", ScopeKey("file_delete", "/sdcard/Download/**")))
        assertNull(grants.allows("other", pathScope))
    }

    @Test fun `an always-scope grant covers any resource of that tool only`() {
        grants.grant("s", ScopeKey("sms_send", ScopeKey.ANY))
        assertNotNull(grants.allows("s", ScopeKey("sms_send", ScopeKey.ANY)))
        assertNull(grants.allows("s", ScopeKey("sms_read", ScopeKey.ANY)))
    }

    @Test fun `grant expires after its TTL and is dropped lazily`() {
        grants.grant("s", ScopeKey("browser_open", "host:example.com"))
        assertNotNull(grants.allows("s", ScopeKey("browser_open", "host:example.com")))
        now += 60_001L
        assertNull(grants.allows("s", ScopeKey("browser_open", "host:example.com")))
        assertTrue(grants.active("s").isEmpty())
    }

    @Test fun `revoke removes one scope and revokeSession clears the conversation`() {
        grants.grant("s", pathScope)
        grants.grant("s", ScopeKey("sms_send", ScopeKey.ANY))
        assertTrue(grants.revoke("s", pathScope))
        assertNull(grants.allows("s", pathScope))
        assertNotNull(grants.allows("s", ScopeKey("sms_send", ScopeKey.ANY)))
        assertEquals(1, grants.revokeSession("s"))
        assertTrue(grants.active("s").isEmpty())
        // deleting an unknown session is not an error
        assertEquals(0, grants.revokeSession("missing"))
    }

    @Test fun `revokeUnder drops path grants under a SAF root across sessions and keeps others`() {
        grants.grant("s1", ScopeKey("file_write", "/sdcard/Download/a/**"))
        grants.grant("s2", ScopeKey("file_write", "/sdcard/Download/**"))
        grants.grant("s2", ScopeKey("file_write", "/sdcard/Documents/**"))
        grants.grant("s2", ScopeKey("sms_send", ScopeKey.ANY))
        val removed = grants.revokeUnder("/sdcard/Download")
        assertEquals(2, removed)
        assertNull(grants.allows("s1", ScopeKey("file_write", "/sdcard/Download/a/**")))
        assertNull(grants.allows("s2", ScopeKey("file_write", "/sdcard/Download/**")))
        assertNotNull(grants.allows("s2", ScopeKey("file_write", "/sdcard/Documents/**")))
        assertNotNull(grants.allows("s2", ScopeKey("sms_send", ScopeKey.ANY)))
        // boundary: /sdcard/DownloadX is not under /sdcard/Download
        assertFalse(ScopeGrants.isUnder("/sdcard/DownloadX/**", "/sdcard/Download"))
        assertTrue(ScopeGrants.isUnder("/sdcard/Download/**", "/sdcard/Download/"))
    }

    @Test fun `derive narrows file tools to their target directory and keeps opaque tools whole`() {
        val root = "/storage/emulated/0"
        val write = ScopeKey.derive("file_write", """{"path":"/sdcard/Download/notes.txt","content":"x"}""", root)
        assertEquals(ScopeKey("file_write", "/storage/emulated/0/Download/**"), write)
        val move = ScopeKey.derive("file_move", """{"items":[{"from":"/sdcard/a.txt","to":"/sdcard/Documents/a.txt"}]}""", root)
        assertEquals(ScopeKey("file_move", "/storage/emulated/0/Documents/**"), move)
        val share = ScopeKey.derive("share_to_app", """{"package":"com.example.app"}""", root)
        assertEquals(ScopeKey("share_to_app", "pkg:com.example.app"), share)
        val open = ScopeKey.derive("browser_open", """{"url":"https://example.com/x"}""", root)
        assertEquals(ScopeKey("browser_open", "host:example.com"), open)
        assertNull(grants.allows("s", write))
        // unknown / absent arguments: the whole tool, never a narrower claim
        assertEquals(ScopeKey("browser_open", ScopeKey.ANY), ScopeKey.derive("browser_open", "{}", root))
        assertEquals(ScopeKey("shell", ScopeKey.ANY), ScopeKey.derive("shell", """{"command":"ls"}""", root))
        // two different files in the same directory share one grant
        assertEquals(write, ScopeKey.derive("file_write", """{"path":"/sdcard/Download/other.txt"}""", root))
    }

    @Test fun `adb_op grants stay bound to one exact op and its arguments`() {
        val root = "/storage/emulated/0"
        val get = ScopeKey.derive("adb_op", """{"op":"GETPROP","args":{"name":"ro.build.version.release"}}""", root)
        val put = ScopeKey.derive("adb_op", """{"op":"SETTINGS_PUT","args":{"namespace":"system","key":"wifi_on","value":"1"}}""", root)
        val otherValue = ScopeKey.derive("adb_op", """{"op":"SETTINGS_PUT","args":{"namespace":"system","key":"wifi_on","value":"0"}}""", root)
        val reordered = ScopeKey.derive("adb_op", """{"op":"SETTINGS_PUT","args":{"value":"1","key":"wifi_on","namespace":"system"}}""", root)
        assertEquals(put, reordered)
        grants.grant("s", get)
        assertNotNull(grants.allows("s", get))
        assertNull(grants.allows("s", put))
        assertNull(grants.allows("s", otherValue))
        assertNull("missing op or args never narrows the scope", grants.allows("s", ScopeKey("adb_op", ScopeKey.ANY)))
    }

    @Test fun `approval bindings verify digest, tool, generation and TTL and consume one shot`() {
        val b = ApprovalBindings(ttlMs = 10_000L, max = 16)
        b.expect("s", "c1", "file_write", "digest-a", generation = 7, now = 100)
        assertNull("matching call passes", b.verify("s", "c1", "file_write", "digest-a", 7, 101))
        assertNull("a consumed binding does not cover a replay", b.verify("s", "c1", "file_write", "digest-a", 7, 102))

        b.expect("s", "c2", "file_write", "digest-b", 7, 100)
        assertNotNull("changed arguments are refused", b.verify("s", "c2", "file_write", "digest-other", 7, 101))

        b.expect("s", "c3", "file_write", "digest-c", 7, 100)
        assertNotNull("another tool is refused", b.verify("s", "c3", "file_delete", "digest-c", 7, 101))

        b.expect("s", "c4", "file_write", "digest-d", 7, 100)
        assertNotNull("an earlier engine run is refused", b.verify("s", "c4", "file_write", "digest-d", 8, 101))

        b.expect("s", "c5", "file_write", "digest-e", 7, 100)
        assertNotNull("an expired binding is refused", b.verify("s", "c5", "file_write", "digest-e", 7, 20_000))

        // direct rule steps / old engines: no binding → no decision here
        assertNull(b.verify("s", "unknown", "file_write", null, 7, 101))
        // a call with no digest at all on the approval side never binds
        b.expect("s", "c6", "file_write", null, 7, 100)
        assertEquals(0, b.size())
    }

    @Test fun `forgetSession drops only that session and the table stays bounded`() {
        val b = ApprovalBindings(ttlMs = 100_000L, max = 4)
        b.expect("s1", "c1", "t", "d", 1, 1)
        b.expect("s2", "c1", "t", "d", 1, 1)
        b.forgetSession("s1")
        assertNull(b.verify("s1", "c1", "t", "d", 1, 2))
        assertNull(b.verify("s2", "c1", "t", "d", 1, 2))
        for (i in 1..10) b.expect("s", "c$i", "t", "d$i", 1, 1_000L + i)
        assertTrue("pruning keeps the table bounded (size=${b.size()})", b.size() <= 4)
    }
}
