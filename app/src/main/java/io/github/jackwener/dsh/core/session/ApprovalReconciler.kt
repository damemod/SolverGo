package io.github.jackwener.dsh.core.session

/**
 * Read-only reconciliation of the local approval ledger.
 *
 * Every allowed approval carries a callId; the execution point records the same callId. This
 * object pairs them without touching arguments or results and reports only gaps (missing
 * approval, approved-but-not-run, failed execution, explicit digest/tool mismatch). It never
 * changes a gate or writes a record — it is an audit view for the user.
 *
 * Direct rule steps intentionally have execution records without an approval record
 * ([ApprovalAudit.SOURCE_RULE_STEPS]); those are not gaps. Entries without a callId cannot be
 * paired and are ignored rather than guessed.
 */
object ApprovalReconciler {
    enum class Kind {
        MISSING_APPROVAL,
        APPROVED_NOT_EXECUTED,
        EXECUTION_FAILED,
        EXECUTED_AFTER_REJECT,
        TOOL_MISMATCH,
        DIGEST_MISMATCH,
        DUPLICATE_DECISION,
        DUPLICATE_EXECUTION,
    }

    data class Gap(
        val kind: Kind,
        val callId: String,
        val tool: String,
        val time: Long,
    )

    private const val ALLOWED_ONCE = ApprovalAudit.RESULT_ALLOWED_ONCE
    private const val ALLOW_SESSION = ApprovalAudit.RESULT_ALLOW_SESSION
    private const val ALLOW_INTENT = ApprovalAudit.RESULT_ALLOW_INTENT
    private const val REJECTED = ApprovalAudit.RESULT_REJECTED

    private fun AuditEntry.isExecution() = stage == ApprovalAudit.STAGE_EXECUTE
    private fun AuditEntry.isAllowed() = !isExecution() && (result == ALLOWED_ONCE || result == ALLOW_SESSION || result == ALLOW_INTENT)
    private fun AuditEntry.isRejected() = !isExecution() && result == REJECTED

    fun reconcile(entries: List<AuditEntry>): List<Gap> {
        val byCall = entries
            .filter { !it.callId.isNullOrBlank() }
            .groupBy { it.sessionId to it.callId!! }
        val gaps = mutableListOf<Gap>()
        byCall.forEach { (key, list) ->
            val callId = key.second
            val approvals = list.filter { !it.isExecution() }
            val executions = list.filter { it.isExecution() }

            if (approvals.isEmpty()) {
                executions.filter { it.source != ApprovalAudit.SOURCE_RULE_STEPS }.forEach { exec ->
                    gaps += Gap(Kind.MISSING_APPROVAL, callId, exec.tool, exec.time)
                }
                return@forEach
            }

            val allowed = approvals.filter { it.isAllowed() }
            val rejected = approvals.filter { it.isRejected() }
            if (allowed.size + rejected.size > 1) {
                gaps += Gap(Kind.DUPLICATE_DECISION, callId, approvals.first().tool, approvals.minOf { it.time })
            }
            if (executions.isNotEmpty() && allowed.isEmpty() && rejected.isNotEmpty()) {
                gaps += Gap(Kind.EXECUTED_AFTER_REJECT, callId, executions.first().tool, executions.minOf { it.time })
                return@forEach
            }
            if (allowed.isEmpty()) return@forEach
            val approval = allowed.first()
            if (executions.isEmpty()) {
                gaps += Gap(Kind.APPROVED_NOT_EXECUTED, callId, approval.tool, approval.time)
                return@forEach
            }
            if (executions.size > 1) {
                // A single approved call should execute once; extras are suspicious even if identical.
                gaps += Gap(Kind.DUPLICATE_EXECUTION, callId, approval.tool, executions[1].time)
            }
            executions.forEach { exec ->
                if (exec.tool != approval.tool) {
                    gaps += Gap(Kind.TOOL_MISMATCH, callId, exec.tool, exec.time)
                } else if (approval.argsDigest != null && exec.argsDigest != null && approval.argsDigest != exec.argsDigest) {
                    gaps += Gap(Kind.DIGEST_MISMATCH, callId, exec.tool, exec.time)
                }
                if (exec.result == ApprovalAudit.EXEC_ERROR || exec.result == ApprovalAudit.EXEC_DENIED) {
                    gaps += Gap(Kind.EXECUTION_FAILED, callId, exec.tool, exec.time)
                }
            }
        }
        return gaps.sortedByDescending { it.time }
    }
}
