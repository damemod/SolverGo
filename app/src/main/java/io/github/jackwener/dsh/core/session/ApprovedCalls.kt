package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.model.Risk
import kotlinx.serialization.Serializable

/**
 * Experience-based permission: a user-ratified call is bound to the tool, BOTH digests
 * (displayed intent + the engine's dispatched args) AND the foreground app.
 *
 * Anti-bypass invariants:
 *  - no widened / app-less rule ever exists: [of] requires a known foreground package, so turning off
 *    accessibility or switching to another app can never inherit a previous app's approval;
 *  - [eligible] is re-evaluated at match time: untrusted content entering the turn, a downgraded
 *    intent or a changed finality/preflight state immediately suspends auto-allow;
 *  - a rejection suspends the exact rule (deny beats allow) until the user explicitly re-ratifies;
 *  - rules expire after [TTL_MS] since their last confirmation, so old approvals do not live forever;
 *  - the execution point's `verifyApproval` still pins the engine's `argsDigest`, and every auto-allow
 *    is recorded in [ApprovalAudit] with `scope = approved-call`.
 *
 * Persisted as a small JSON list in Settings DataStore: no schema change, no raw arguments.
 */
@Serializable
data class ApprovedCall(
    val tool: String,
    val argsDigest: String,
    val intentDigest: String,
    /** Foreground package at ratification; always non-null for stored rules. */
    val foreground: String? = null,
    /** A rejection suspends this exact rule (deny beats allow) until the user re-ratifies it. */
    val suspended: Boolean = false,
    val lastAt: Long = 0L,
    /** App-computed arguments digest (defends against a mismatched engine-reported digest). */
    val localArgsDigest: String? = null,
    /** SolverGo versionCode at ratification; an app update invalidates old exact rules. */
    val appVersion: Int? = null,
)

object ApprovedCalls {
    const val MAX = 40
    const val TTL_MS = 30L * 24 * 60 * 60 * 1000

    /** Only delegable calls with a double binding can be ratified; [ApprovalContext.canDelegate] owns the boundary. */
    fun eligible(ctx: ApprovalContext): Boolean =
        ctx.canDelegate && !ctx.untrusted &&
            ctx.consent.dispatchedArgsDigest != null && ctx.localArgsDigest != null

    fun of(ctx: ApprovalContext, foreground: String?, appVersion: Int? = null,
           now: Long = System.currentTimeMillis()): ApprovedCall? =
        if (!eligible(ctx) || foreground.isNullOrBlank()) null else ApprovedCall(
            tool = ctx.tool,
            argsDigest = ctx.consent.dispatchedArgsDigest!!,
            intentDigest = ctx.consent.displayedIntentDigest,
            foreground = foreground,
            localArgsDigest = ctx.localArgsDigest,
            appVersion = appVersion,
            lastAt = now,
        )

    /** Exact call AND same foreground context AND still eligible AND no denial AND not expired. */
    fun matches(list: List<ApprovedCall>, ctx: ApprovalContext, foreground: String?,
                now: Long = System.currentTimeMillis(), appVersion: Int? = null): Boolean {
        if (!eligible(ctx) || foreground.isNullOrBlank()) return false
        val digest = ctx.consent.dispatchedArgsDigest ?: return false
        return list.any {
            it.tool == ctx.tool && it.argsDigest == digest &&
                it.intentDigest == ctx.consent.displayedIntentDigest &&
                it.foreground == foreground && !it.suspended &&
                now >= it.lastAt && now - it.lastAt <= TTL_MS &&
                (it.localArgsDigest == null || it.localArgsDigest == ctx.localArgsDigest) &&
                (appVersion == null || it.appVersion == appVersion)
        }
    }

    /** A rejection in this exact context suspends auto-allow until the user explicitly re-ratifies. */
    fun recordDeny(list: List<ApprovedCall>, ctx: ApprovalContext, foreground: String?, now: Long): List<ApprovedCall> {
        val digest = ctx.consent.dispatchedArgsDigest ?: return list
        return prune(list, now).map { r ->
            if (r.tool == ctx.tool && r.argsDigest == digest && r.intentDigest == ctx.consent.displayedIntentDigest &&
                (r.localArgsDigest == null || r.localArgsDigest == ctx.localArgsDigest) &&
                !foreground.isNullOrBlank() && r.foreground == foreground) r.copy(suspended = true, lastAt = now)
            else r
        }
    }

    /** Re-ratifying clears any prior suspension. */
    fun recordAllow(list: List<ApprovedCall>, call: ApprovedCall, now: Long): List<ApprovedCall> =
        add(list, call.copy(suspended = false, lastAt = now))

    /** True when the same call was ratified in another app: offers an explicit per-app card hint only. */
    fun crossApp(list: List<ApprovedCall>, ctx: ApprovalContext, foreground: String?): Boolean =
        eligible(ctx) && !foreground.isNullOrBlank() && list.any {
            it.tool == ctx.tool && it.argsDigest == ctx.consent.dispatchedArgsDigest &&
                it.intentDigest == ctx.consent.displayedIntentDigest && it.foreground != foreground &&
                !it.suspended && (it.localArgsDigest == null || it.localArgsDigest == ctx.localArgsDigest)
        }

    /** Drop rules whose TTL has elapsed (called on settings writes and listings). */
    fun prune(list: List<ApprovedCall>, now: Long = System.currentTimeMillis()): List<ApprovedCall> =
        list.filter { now >= it.lastAt && now - it.lastAt <= TTL_MS }

    /**
     * Display-only filter for the grants sheet (B02 P-A1-06/08): the rules [matches] could still
     * honor right now — TTL-fresh and ratified by this app version. Never changes matching: the
     * gate keeps using [matches] over the full stored list.
     */
    fun displayable(list: List<ApprovedCall>, now: Long = System.currentTimeMillis(), appVersion: Int? = null): List<ApprovedCall> =
        prune(list, now).filter { appVersion == null || it.appVersion == appVersion }

    /** Newest first, capped, de-duplicated by exact (tool, digests, foreground). */
    fun add(list: List<ApprovedCall>, call: ApprovedCall, now: Long = System.currentTimeMillis()): List<ApprovedCall> =
        (listOf(call.copy(suspended = false,
            lastAt = if (call.lastAt == 0L) now else call.lastAt)) +
            prune(list, now).filter { it.tool != call.tool || it.argsDigest != call.argsDigest ||
                it.intentDigest != call.intentDigest || it.foreground != call.foreground }).take(MAX)
}
