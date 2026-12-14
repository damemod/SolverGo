package io.github.jackwener.dsh.core.session

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests for P1′-SEC T1-2 approval↔execution argument binding. No Android API.
 * Covers: identical args pass, drift rejected, one-shot consumption, canonical order handling,
 * blank/unparseable fail-closed, discard, session isolation, and the no-record engine-auto path.
 */
class ApprovalArgsBindingTest {

    private fun json(s: String) = Json.parseToJsonElement(s) as JsonObject

    @Test fun `identical arguments pass verification`() {
        val b = ApprovalArgsBinding()
        b.record("s", "c", """{"path":"/sdcard/a","recursive":true}""")
        assertTrue(b.verify("s", "c", json("""{"path":"/sdcard/a","recursive":true}""")))
    }

    @Test fun `drifted arguments are rejected`() {
        val b = ApprovalArgsBinding()
        b.record("s", "c", """{"path":"/sdcard/a"}""")
        assertFalse(b.verify("s", "c", json("""{"path":"/sdcard/b"}""")))
    }

    @Test fun `verification consumes the record once and refuses replay`() {
        val b = ApprovalArgsBinding()
        b.record("s", "c", """{"a":1}""")
        assertTrue(b.verify("s", "c", json("""{"a":1}""")))
        // Replay of the same (session, call) is now a settled key: fail closed.
        assertFalse(b.verify("s", "c", json("""{"a":999}""")))
    }

    @Test fun `a failed verification also burns the record`() {
        val b = ApprovalArgsBinding()
        b.record("s", "c", """{"a":1}""")
        assertFalse(b.verify("s", "c", json("""{"a":2}"""))) // drift refused
        assertFalse(b.verify("s", "c", json("""{"a":2}"""))) // replay refused
    }

    @Test fun `canonical form ignores object key order but not array order`() {
        val b = ApprovalArgsBinding()
        b.record("s", "c", """{"a":1,"b":{"x":2,"y":3}}""")
        assertTrue(b.verify("s", "c", json("""{"b":{"y":3,"x":2},"a":1}""")))
        val b2 = ApprovalArgsBinding()
        b2.record("s", "c", """{"tags":["a","b"]}""")
        assertFalse(b2.verify("s", "c", json("""{"tags":["b","a"]}""")))
    }

    @Test fun `blank and unparseable args bind to empty object fail closed`() {
        val blank = ApprovalArgsBinding()
        blank.record("s", "c", "")
        assertFalse(blank.verify("s", "c", json("""{"a":1}""")))
        val bad = ApprovalArgsBinding()
        bad.record("s", "c", "not-json")
        assertFalse(bad.verify("s", "c", json("""{"a":1}""")))
    }

    @Test fun `discard refuses a replay of the rejected call`() {
        val b = ApprovalArgsBinding()
        b.record("s", "c", """{"a":1}""")
        b.discard("s", "c")
        assertFalse(b.verify("s", "c", json("""{"a":2}""")))
    }

    @Test fun `a record cannot be consumed from another session or call`() {
        val b = ApprovalArgsBinding()
        b.record("s1", "c1", """{"v":1}""")
        // Different session sees no record (engine-auto path); the s1 record is untouched.
        assertTrue(b.verify("s2", "c1", json("""{"v":2}""")))
        // s1's own record still enforces its approved args.
        assertFalse(b.verify("s1", "c1", json("""{"v":2}""")))
    }

    @Test fun `no record means engine auto-allowed call passes`() {
        val b = ApprovalArgsBinding()
        assertTrue(b.verify("s", "never-approved", json("""{"anything":true}""")))
    }

    // Regression: approval/request carries no args and tool/call is emitted after pre-execute,
    // so a genuinely approved call records null. It must still run once; replay/drift still fail.
    @Test fun `args unavailable at approval time bind on first execution and still fail closed on replay`() {
        val b = ApprovalArgsBinding()
        b.record("s", "c", null) // approval card had no args to show
        assertTrue(b.verify("s", "c", json("""{"command":"id"}""")))  // real first execution passes
        assertFalse(b.verify("s", "c", json("""{"command":"rm -rf /sdcard"}"""))) // replay refused
    }

    @Test fun `a fresh approval after a pending-bind replay re-arms the call`() {
        val b = ApprovalArgsBinding()
        b.record("s", "c", null)
        assertTrue(b.verify("s", "c", json("""{"command":"id"}""")))
        assertFalse(b.verify("s", "c", json("""{"command":"id"}"""))) // settled
        b.record("s", "c", null) // new card, new approval for same key
        assertTrue(b.verify("s", "c", json("""{"command":"whoami"}""")))
    }
}
