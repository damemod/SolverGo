package io.github.jackwener.dsh.core.capability

import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Handled Quarantine kernel (Q-27②): stores raw untrusted tool text behind a session-scoped handle
 * so the privileged model normally sees only the validated structured record plus `raw_ref(id, chars)`.
 * Handles are bounded by TTL, entry count and total bytes; a missing/expired handle fails closed with
 * a clear message. The same store caches validated structured records by `tool + sha256(text)` so an
 * unchanged screen/content never spends a second Q-LLM call. Pure JVM logic, no Android dependency.
 */
class UntrustedRawStore(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val maxEntries: Int = 64,
    private val maxBytes: Int = 4 * 1024 * 1024,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private data class Entry(val id: String, val sessionId: String, val text: String, val createdAt: Long)
    private data class Cached(val structured: String, val createdAt: Long)

    private val entries = ConcurrentHashMap<String, Entry>()
    private val cache = ConcurrentHashMap<String, Cached>()
    private val totalBytes = java.util.concurrent.atomic.AtomicInteger()

    /** Store raw text, returning a handle id valid only for [sessionId]. */
    fun put(sessionId: String, text: String): String {
        purge()
        val bytes = text.toByteArray(Charsets.UTF_8).size
        if (bytes > maxBytes) return ""
        while (entries.size >= maxEntries || (totalBytes.get() + bytes) > maxBytes) {
            val oldest = entries.entries.minByOrNull { it.value.createdAt } ?: break
            entries.remove(oldest.key)?.let { totalBytes.addAndGet(-it.text.toByteArray(Charsets.UTF_8).size) }
        }
        val id = "r_" + UUID.randomUUID().toString().replace("-", "").take(12)
        entries[id] = Entry(id, sessionId, text, clock())
        totalBytes.addAndGet(bytes)
        return id
    }

    /** Resolve [id] for the same session; null when unknown, expired or from another session. */
    fun get(id: String, sessionId: String): String? {
        purge()
        val e = entries[id] ?: return null
        return if (e.sessionId == sessionId) e.text else null
    }

    fun cached(tool: String, text: String): String? {
        val hit = cache[fingerprint(tool, text)] ?: return null
        return if (clock() - hit.createdAt <= ttlMs) hit.structured else null
    }

    fun cache(tool: String, text: String, structured: String) {
        purge()
        if (cache.size >= maxEntries) {
            cache.entries.minByOrNull { it.value.createdAt }?.let { cache.remove(it.key) }
        }
        cache[fingerprint(tool, text)] = Cached(structured, clock())
    }

    private fun purge() {
        val now = clock()
        entries.entries.removeIf { (_, e) ->
            val expired = now - e.createdAt > ttlMs
            if (expired) totalBytes.addAndGet(-e.text.toByteArray(Charsets.UTF_8).size)
            expired
        }
        cache.entries.removeIf { (_, c) -> now - c.createdAt > ttlMs }
    }

    companion object {
        const val DEFAULT_TTL_MS = 10 * 60_000L

        /** Stable content fingerprint for cache keys and loop-guard correlation. */
        fun fingerprint(tool: String, text: String): String {
            val md = MessageDigest.getInstance("SHA-256")
            val bytes = md.digest((tool + "\n" + text).toByteArray(Charsets.UTF_8))
            return bytes.joinToString("") { "%02x".format(it) }
        }

        /** Envelope the privileged model sees: structured record plus a raw handle, never raw by default. */
        fun envelope(tool: String, structured: String, handle: String, chars: Int): String =
            "<untrusted source=\"${attr(tool)}\">\n$structured\n[raw_ref id=\"${attr(handle)}\" chars=\"$chars\"/>\n</untrusted>"

        /**
         * Degraded envelope when Q-LLM failed: the raw text is NOT expanded into the privileged
         * model's context. It stays behind the same session-scoped handle, so a read still works
         * via read_untrusted but a safety-filter outage cannot auto-expand unfiltered content.
         */
        fun degraded(tool: String, handle: String, chars: Int, reason: String): String = buildString {
            append("<untrusted source=\"").append(attr(tool)).append("\" quarantine_degraded=\"").append(attr(reason)).append("\">\n")
            append("Q-LLM unavailable; the raw text was not expanded.\n")
            if (handle.isNotEmpty()) append("[raw_ref id=\"").append(attr(handle)).append("\" chars=\"").append(chars).append("\"/]\n")
            else append("(the raw text exceeded the handle limit and is unavailable)\n")
            append("</untrusted>")
        }

        /** Tool names and reasons are data inside an XML-like attribute, never markup. */
        private fun attr(s: String): String = s.replace("&", "&amp;").replace("\"", "&quot;")
            .replace("<", "&lt;").replace(">", "&gt;")
    }
}
