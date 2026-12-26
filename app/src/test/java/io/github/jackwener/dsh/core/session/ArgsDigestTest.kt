package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.engine.RpcJson
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Local argument digest closes the engine-digest-label TOCTOU gap. */
class ArgsDigestTest {
    private fun obj(text: String) = RpcJson.parseToJsonElement(text) as JsonObject

    @Test fun `canonical digest ignores whitespace and key order`() {
        val a = ArgsDigest.of(obj("""{"path":"/sdcard/a.txt","offset":1}"""))
        val b = ArgsDigest.of(""" { "offset" : 1, "path" : "/sdcard/a.txt" } """)
        assertEquals(a, b)
    }

    @Test fun `different arguments produce different digests`() {
        assertNotEquals(
            ArgsDigest.of(obj("""{"path":"/sdcard/a.txt"}""")),
            ArgsDigest.of(obj("""{"path":"/sdcard/b.txt"}""")),
        )
        assertNotEquals(
            ArgsDigest.of(obj("""{"path":"/sdcard/a.txt","mode":"read"}""")),
            ArgsDigest.of(obj("""{"path":"/sdcard/a.txt"}""")),
        )
    }

    @Test fun `invalid raw arguments have no digest`() {
        assertNull(ArgsDigest.of(null))
        assertNull(ArgsDigest.of(""))
        assertNull(ArgsDigest.of("{not json"))
        assertNull(ArgsDigest.of("null"))
    }
}
