package io.github.jackwener.dsh.core.capability.tools

import java.net.InetAddress

/**
 * Pure IP-range policy for the agent browser's SSRF/loopback guard (JVM-unit-testable, no Android API).
 *
 * The review finding: BrowserTools.allowedUrl only matched hostname *text*, so a DNS name such as
 * `127.0.0.1.nip.io` (which resolves to 127.0.0.1) passed. Callers must resolve the hostname and
 * run every resolved address through [isForbidden]; any forbidden address fails closed.
 */
object NetworkTargetPolicy {
    /** True when [addr] must not be reachable by the agent browser. */
    fun isForbidden(addr: InetAddress): Boolean {
        if (addr.isLoopbackAddress || addr.isLinkLocalAddress || addr.isSiteLocalAddress ||
            addr.isMulticastAddress || addr.isAnyLocalAddress) return true
        val b = addr.address
        when (b.size) {
            4 -> {
                val a = b[0].toInt() and 0xff
                val c = b[1].toInt() and 0xff
                val d = b[2].toInt() and 0xff
                if (a == 0) return true                       // 0.0.0.0/8
                if (a == 10) return true                      // 10/8 private
                if (a == 100 && c in 64..127) return true     // 100.64/10 CGNAT
                if (a == 127) return true                     // 127/8 loopback
                if (a == 169 && c == 254) return true         // 169.254/16 link-local
                if (a == 172 && c in 16..31) return true      // 172.16/12 private
                if (a == 192 && c == 168) return true         // 192.168/16 private
                // IETF protocol assignments 192.0.0.0/24 only — require the THIRD octet == 0,
                // otherwise 192.0.0.0/16 would over-block public ranges such as 192.0.78.17.
                if (a == 192 && c == 0 && d == 0) return true  // 192.0.0/24
                if (a == 198 && (c == 18 || c == 19)) return true // 198.18/15 benchmarking
                if (a >= 224) return true                     // 224/4 multicast + 240/4 reserved
            }
            16 -> {
                // ::ffff:a.b.c.d IPv4-mapped: judge the embedded v4.
                if (b[0] == 0.toByte() && b[1] == 0.toByte() && b[2] == 0.toByte() && b[3] == 0.toByte() &&
                    b[4] == 0.toByte() && b[5] == 0.toByte() && b[6] == 0.toByte() && b[7] == 0.toByte() &&
                    b[8] == 0.toByte() && b[9] == 0.toByte() &&
                    (b[10].toInt() and 0xff) == 0xff && (b[11].toInt() and 0xff) == 0xff) {
                    return isForbidden(InetAddress.getByAddress(b.copyOfRange(12, 16)))
                }
                if ((b[0].toInt() and 0xfe) == 0xfc) return true // fc00::/7 unique-local
                // fe80::/10 link-local is covered by isLinkLocalAddress above.
            }
        }
        return false
    }

    /** Resolve [host] and return true only when every address is safe (fail closed on error/empty). */
    fun allAddressesSafe(host: String): Boolean {
        val h = host.trim().trim('[', ']')
        if (h.isEmpty()) return false
        val addrs = try { InetAddress.getAllByName(h) } catch (_: Throwable) { return false }
        if (addrs.isEmpty()) return false
        return addrs.none { isForbidden(it) }
    }
}
