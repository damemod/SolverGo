package io.github.jackwener.dsh.core.session

import io.github.jackwener.dsh.core.capability.ToolDescriptor
import io.github.jackwener.dsh.core.capability.ToolSources
import io.github.jackwener.dsh.core.capability.Frame
import io.github.jackwener.dsh.core.capability.UiElement
import io.github.jackwener.dsh.core.model.Risk

/**
 * One immutable snapshot of the inputs and derived predicates for a single approval decision.
 * Groups the values that [SessionStore.approve] previously derived as scattered locals so the
 * decision branches and the audit record see the exact same facts. Deliberately NOT a policy
 * engine: the permission-preset branches and their opt-in/audit-degradation semantics stay in
 * SessionStore.approve, unchanged.
 *
 * Pure and JVM-testable — no Android dependencies.
 */
data class ApprovalContext(
    val tool: String,
    val args: String?,
    val descriptor: ToolDescriptor?,
    val risk: Risk,
    val outward: Boolean,
    val scope: ScopeKey,
    val intent: ApprovalIntent.Data,
    val consent: ApprovalIntent.ConsentBinding,
    val untrusted: Boolean,
    val unrestricted: Boolean,
    val fullCapability: Boolean,
    val onceOnly: Boolean,
    val unverifiable: Boolean,
    val presetOnce: Boolean,
    val finalitySink: Boolean,
    val canDelegate: Boolean,
    val contentSource: String,
    /** Target semantic verdict for a node-resolved `screen_tap`; null for every other call. */
    val target: ScreenTargetPolicy.Assessment? = null,
) {
    val unrestrictedOptIn: Boolean get() = unrestricted && fullCapability
    /** App-computed digest of [args]; computed once per snapshot, independent of the engine-reported `argsDigest`. */
    val localArgsDigest: String? = ArgsDigest.of(args)

    /**
     * Single predicate for offering a persistent session grant, consuming it, and merging identical
     * approvals: the card's option and the gate's consumption can never drift apart.
     * [untrustedNow] lets the decision point re-check live untrusted content after a card was shown.
     */
    fun canGrantSession(untrustedNow: Boolean = untrusted): Boolean = delegableGrant(
        tool, args, risk, finalitySink, unrestricted, untrustedNow, intent.confidence,
        descriptor?.preflightVerifiable ?: false, outward, target,
    )

    /**
     * 通知快答资格（只从这里问）：通知栏两个按钮能否代答这一单，完全由本快照的字段决定，
     * 调用方不再自己拼 risk/outward/preflight/confidence。[previewTruncated] 是通知预览文本
     * 是否被显示层截断（预览长度上限），由调用方按实际文本传入。
     */
    fun quickAnswerEligible(previewTruncated: Boolean): Boolean = NotificationApproval.allowsQuickAnswer(
        tool, risk, outward, descriptor?.preflightVerifiable ?: false, intent.confidence, previewTruncated,
        onceOnly = onceOnly,
    )

    companion object {
        /** Shared by [build] and [canGrantSession] so issuance and consumption cannot drift. */
        private fun delegableGrant(
            tool: String, args: String?, risk: Risk, finalitySink: Boolean, unrestricted: Boolean,
            untrusted: Boolean, semanticOk: Boolean, preflightVerifiable: Boolean,
            outward: Boolean, target: ScreenTargetPolicy.Assessment?,
        ): Boolean = ApprovalEligibility.canDelegate(
            tool, args, risk, finalitySink, unrestricted, untrusted, semanticOk, preflightVerifiable,
        ) && !outward && !ApprovalPolicy.needsExplicitCard(tool) &&
            target?.level != ScreenTargetPolicy.Level.DANGEROUS

        /**
         * Builds the snapshot with the exact predicates used by the existing approval branches.
         * [outward] and [scope] are computed by the caller because they need Android's external root.
         */
        fun build(
            tool: String,
            args: String?,
            descriptor: ToolDescriptor?,
            outward: Boolean,
            scope: ScopeKey,
            untrusted: Boolean,
            fullCapability: Boolean,
            dispatchedArgsDigest: String?,
            boundAt: Long,
            targetFrame: Pair<Frame, UiElement>? = null,
        ): ApprovalContext {
            val risk = ApprovalEligibility.effectiveRisk(tool, args, descriptor?.risk ?: Risk.write)
            val target = ScreenTargetPolicy.classify(tool, args, targetFrame?.second, targetFrame?.first?.packageName, targetFrame?.first)
            val intent = ApprovalIntent.project(tool, args, target)
            val consent = ApprovalIntent.binding(intent, dispatchedArgsDigest, boundAt)
            val unrestricted = tool in ApprovalEligibility.UNRESTRICTED_TOOLS
            val unrestrictedOptIn = unrestricted && fullCapability
            val onceOnly = ApprovalEligibility.requiresOnce(tool, args)
            // Only a non-read tool without a deterministic read interface is unverifiable. A read-only
            // call has no side effects whose premise could be checked before acting, so it must not
            // force a per-call card merely because its descriptor omits preflight probes.
            val unverifiable = ApprovalEligibility.isUnverifiable(descriptor?.preflightVerifiable ?: true, risk)
            // A consequence-graded tap (send/delete/system chrome) is never preset-auto-allowed;
            // autonomous full-capability shell keeps its explicit opt-in exception.
            val presetOnce = onceOnly || target?.level == ScreenTargetPolicy.Level.DANGEROUS ||
                (unverifiable && !(unrestricted && unrestrictedOptIn))
            val finalitySink = descriptor?.finalitySink == true && !unrestricted
            val canDelegate = delegableGrant(
                tool, args, risk, finalitySink, unrestricted, untrusted, intent.confidence,
                descriptor?.preflightVerifiable ?: false, outward, target,
            )
            return ApprovalContext(
                tool = tool, args = args, descriptor = descriptor, risk = risk, outward = outward,
                scope = scope, intent = intent, consent = consent, untrusted = untrusted,
                unrestricted = unrestricted, fullCapability = fullCapability, onceOnly = onceOnly,
                unverifiable = unverifiable, presetOnce = presetOnce, finalitySink = finalitySink,
                canDelegate = canDelegate, contentSource = ToolSources.sourceOf(tool),
                target = target,
            )
        }
    }
}
