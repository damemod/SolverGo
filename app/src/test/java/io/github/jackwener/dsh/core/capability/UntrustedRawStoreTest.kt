package io.github.jackwener.dsh.core.capability

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UntrustedRawStoreTest {
    @Test fun `handles are session scoped, cached by content fingerprint, and bounded by ttl`() {
        var now = 1_000L
        val store = UntrustedRawStore(ttlMs = 1_000L, clock = { now })
        val id = store.put("s1", "raw title / uploader / views")
        assertEquals("raw title / uploader / views", store.get(id, "s1"))
        assertNull(store.get(id, "s2"))
        store.cache("screen_read", "raw title / uploader / views", "[structured]\ntitle: raw\n[/structured]")
        assertEquals("[structured]\ntitle: raw\n[/structured]", store.cached("screen_read", "raw title / uploader / views"))
        assertNull(store.cached("web_fetch", "raw title / uploader / views"))
        now += 1_001L
        assertNull(store.get(id, "s1"))
        assertNull(store.cached("screen_read", "raw title / uploader / views"))
        val env = UntrustedRawStore.envelope("screen_read", "[structured]\n...\n[/structured]", "r_abc", 42)
        assertTrue(env, env.contains("<untrusted source=") && env.contains("screen_read"))
        assertTrue(env, env.contains("[raw_ref id=") && env.contains("r_abc") && env.contains("chars=") && env.contains("42"))
        val deg = UntrustedRawStore.degraded("web_fetch", "r_abc", 42, "429")
        assertTrue(deg, deg.contains("quarantine_degraded=\"429\"") && deg.contains("[raw_ref id=\"r_abc\" chars=\"42\"/]"))
        assertFalse("degraded envelope must not dump raw text", deg.contains("raw body"))
    }

    @Test fun `envelope escapes attribute values so a tool name cannot break out of the boundary`() {
        val env = UntrustedRawStore.envelope("x\" <untrusted>", "data", "r_1", 4)
        assertTrue(env.startsWith("<untrusted source=\"x&quot; &lt;untrusted&gt;\">"))
        assertTrue(env.endsWith("</untrusted>"))
    }
}
