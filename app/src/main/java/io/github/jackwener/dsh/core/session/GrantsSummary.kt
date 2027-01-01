package io.github.jackwener.dsh.core.session

/**
 * Pure counting behind the grants sheet (授权与记忆, B02 P-A1-06): the shield/menu count and the
 * "全部撤销" entry must cover exactly the four grant families the panel shows — session scopes,
 * task-scoped intents, remembered exact calls (global, display-filtered by TTL/app version) and
 * screen targets (current epoch only). `experienceEnabled` is a global switch, not a grant: it is
 * never counted and never revoked by "全部撤销".
 */
object GrantsSummary {
    data class Counts(
        val sessionScopes: Int,
        val taskIntents: Int,
        val rememberedCalls: Int,
        /** Screen targets trusted at the current epoch — the only ones still effective. */
        val screenActive: Int,
        /** Older-epoch screen rows: no longer effective, but still shown with their revoke button. */
        val screenStale: Int,
    ) {
        /** The four effective grant families; the number shown by the shield/menu description. */
        val total: Int get() = sessionScopes + taskIntents + rememberedCalls + screenActive

        /** "全部撤销" shows when anything revocable is on the panel (stale screen rows keep theirs). */
        val hasRevocable: Boolean get() = total > 0 || screenStale > 0
    }

    fun count(
        scopeGrantsCount: Int,
        intentGrantsCount: Int,
        approvedCalls: List<ApprovedCall>,
        now: Long = System.currentTimeMillis(),
        appVersion: Int? = null,
        screenTrusted: Map<String, Long> = emptyMap(),
        screenEpoch: Long = 0L,
    ): Counts {
        var active = 0
        var stale = 0
        for (epoch in screenTrusted.values) if (epoch == screenEpoch) active++ else stale++
        return Counts(
            sessionScopes = scopeGrantsCount,
            taskIntents = intentGrantsCount,
            rememberedCalls = ApprovedCalls.displayable(approvedCalls, now, appVersion).size,
            screenActive = active,
            screenStale = stale,
        )
    }
}
