package io.github.jackwener.dsh.core.capability.tools

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

/** JVM unit tests for the browser's IP-range guard. Deterministic: literal addresses only. */
class NetworkTargetPolicyTest {
    private fun forbidden(s: String) = NetworkTargetPolicy.isForbidden(InetAddress.getByName(s))

    @Test fun `loopback and unspecified are forbidden`() {
        assertTrue(forbidden("127.0.0.1")); assertTrue(forbidden("127.1.2.3"))
        assertTrue(forbidden("0.0.0.0")); assertTrue(forbidden("::1")); assertTrue(forbidden("::"))
    }

    @Test fun `private and link-local ranges are forbidden`() {
        assertTrue(forbidden("10.0.0.1")); assertTrue(forbidden("172.16.0.1")); assertTrue(forbidden("172.31.255.255"))
        assertTrue(forbidden("192.168.1.1")); assertTrue(forbidden("169.254.169.254"))
        assertTrue(forbidden("100.64.0.1")); assertTrue(forbidden("198.18.0.1"))
        assertTrue(forbidden("192.0.0.1")); assertTrue(forbidden("192.0.0.9"))
    }

    @Test fun `ipv6 unique local and mapped loopback are forbidden`() {
        assertTrue(forbidden("fc00::1")); assertTrue(forbidden("fd12:3456::1")); assertTrue(forbidden("fe80::1"))
        assertTrue(forbidden("::ffff:127.0.0.1")); assertTrue(forbidden("::ffff:10.0.0.1"))
    }

    @Test fun `public addresses are allowed`() {
        assertFalse(forbidden("8.8.8.8")); assertFalse(forbidden("1.1.1.1"))
        assertFalse(forbidden("93.184.216.34")); assertFalse(forbidden("2606:4700:4700::1111"))
        assertFalse(forbidden("172.32.0.1")); assertFalse(forbidden("11.0.0.1"))
        // 192.0.0.0/24 is forbidden but the wider 192.0.0.0/16 is NOT — do not over-block.
        assertFalse(forbidden("192.0.78.17"))
    }

    @Test fun `allAddressesSafe fails closed on bad host`() {
        assertFalse(NetworkTargetPolicy.allAddressesSafe(""))
        assertFalse(NetworkTargetPolicy.allAddressesSafe("this-host-does-not-exist.invalid"))
    }
}
