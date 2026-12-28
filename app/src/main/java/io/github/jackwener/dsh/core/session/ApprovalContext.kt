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

    companion object {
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
            // Only an explicit descriptor flag tightens the preset fast path; engine built-ins keep
            // the existing preset semantics (their cards still say they cannot be pre-verified).
            val unverifiable = ApprovalEligibility.isUnverifiable(descriptor?.preflightVerifiable ?: true, risk) &&
                descriptor?.preflightVerifiable == false
            // A node-resolved reversible navigation tap has a known target, so its consequence is
            // pre-verifiable for the preset fast path. Dangerous and unknown targets keep once-only.
            val navigable = target?.level == ScreenTargetPolicy.Level.NAVIGATION
            val presetOnce = onceOnly || (unverifiable && !navigable && !(unrestricted && unrestrictedOptIn))
            val finalitySink = descriptor?.finalitySink == true && !unrestricted
            val canDelegate = ApprovalEligibility.canDelegate(
                tool, args, risk, finalitySink, unrestricted, untrusted, intent.confidence,
                descriptor?.preflightVerifiable ?: false,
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
