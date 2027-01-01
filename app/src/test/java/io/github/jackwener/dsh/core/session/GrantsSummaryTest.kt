package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure counting behind the grants sheet (授权与记忆, B02 P-A1-06): the shield/menu count and the
 * "revoke all" entry must cover all four grant families the panel shows — session scopes,
 * task-scoped intents, remembered exact calls (global, display-filtered) and screen targets
 * (current epoch only). `experienceEnabled` is a switch, not a grant: never counted.
 */
class GrantsSummaryTest {
    private fun call(lastAt: Long = 1_000L, appVersion: Int? = null, foreground: String? = "app.a", suspended: Boolean = false) =
        ApprovedCall(tool = "file_read", argsDigest = "d", intentDigest = "i", foreground = foreground,
            suspended = suspended, lastAt = lastAt, appVersion = appVersion)

    @Test fun `counts the four families and experienceEnabled is not a grant`() {
        val now = 1_000L
        val c = GrantsSummary.count(
            scopeGrantsCount = 2, intentGrantsCount = 1,
            approvedCalls = listOf(call(lastAt = now - 10, appVersion = 7)),
            now = now, appVersion = 7,
            screenTrusted = mapOf("k1" to 5L), screenEpoch = 5L,
        )
        assertEquals(2, c.sessionScopes)
        assertEquals(1, c.taskIntents)
        assertEquals(1, c.rememberedCalls)
        assertEquals(1, c.screenActive)
        assertEquals(5, c.total)
        assertTrue(c.hasRevocable)
    }

    @Test fun `remembered calls are display-filtered by TTL and app version`() {
        val now = 1_000L
        val fresh = call(lastAt = now - 10, appVersion = 7)
        val expired = call(lastAt = now - ApprovedCalls.TTL_MS - 1, appVersion = 7)
        val oldVersion = call(lastAt = now - 10, appVersion = 6)
        val c = GrantsSummary.count(scopeGrantsCount = 0, intentGrantsCount = 0,
            approvedCalls = listOf(fresh, expired, oldVersion), now = now, appVersion = 7)
        assertEquals(1, c.rememberedCalls)
    }

    @Test fun `screen targets count only the current epoch`() {
        val c = GrantsSummary.count(scopeGrantsCount = 0, intentGrantsCount = 0, approvedCalls = emptyList(),
            screenTrusted = mapOf("live" to 5L, "stale" to 4L), screenEpoch = 5L)
        assertEquals(1, c.screenActive)
        assertEquals(1, c.screenStale)
        assertEquals(1, c.total)
    }

    @Test fun `revoke-all entry stays when only remembered calls or screen targets exist`() {
        val now = 1_000L
        assertTrue(GrantsSummary.count(scopeGrantsCount = 0, intentGrantsCount = 0,
            approvedCalls = listOf(call(lastAt = now - 10, appVersion = 7)), now = now, appVersion = 7).hasRevocable)
        val onlyScreen = GrantsSummary.count(scopeGrantsCount = 0, intentGrantsCount = 0, approvedCalls = emptyList(),
            screenTrusted = mapOf("k" to 5L), screenEpoch = 5L)
        assertTrue(onlyScreen.hasRevocable)
        // Even stale-only screen rows keep a revoke entry, so the panel never strands old data.
        val onlyStale = GrantsSummary.count(scopeGrantsCount = 0, intentGrantsCount = 0, approvedCalls = emptyList(),
            screenTrusted = mapOf("k" to 4L), screenEpoch = 5L)
        assertFalse(onlyStale.total > 0)
        assertTrue(onlyStale.hasRevocable)
        // And with nothing at all there is nothing to revoke.
        val none = GrantsSummary.count(scopeGrantsCount = 0, intentGrantsCount = 0, approvedCalls = emptyList())
        assertFalse(none.hasRevocable)
        assertEquals(0, none.total)
    }
}
