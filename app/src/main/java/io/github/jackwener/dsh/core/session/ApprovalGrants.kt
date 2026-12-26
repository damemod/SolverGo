package io.github.jackwener.dsh.core.session

import java.util.concurrent.ConcurrentHashMap

/**
 * 审批→执行绑定表：引擎侧在 `approval/request` 携带 `argsDigest`（审批时已组装参数的摘要），
 * 设备工具执行时 `capability/invoke` 再带一次同源摘要；App 在执行前比对，并绑定引擎 generation。
 *
 *  - 只有经过 App [SessionStore.approve] 的允许判定才登记绑定；规则 steps 直调（无审批链）不登记 → 未覆盖，照常放行。
 *  - 绑定一次即消费（one-shot）；过期（[ttlMs]）或超量时按最旧淘汰。
 *  - 有绑定而摘要/工具名/generation 不符 → 拒绝（fail-closed），错误码 `approval_mismatch`；
 *    [requireBinding] 为真时**无绑定也拒绝**（非 read 能力调用，零信任：不信任引擎侧自决放行）。
 */
data class ApprovalBinding(
    val tool: String,
    val digest: String,
    val generation: Int,
    val at: Long,
    /** What the card displayed and the args digest the engine will execute (same callId in the audit). */
    val consent: ApprovalIntent.ConsentBinding? = null,
    /** App-computed digest of the approved arguments; closes the engine-label-only TOCTOU gap. */
    val localDigest: String? = null,
)

class ApprovalBindings(private val ttlMs: Long = 10 * 60_000L, private val max: Int = 512) {
    private val map = ConcurrentHashMap<String, ApprovalBinding>()

    private fun key(sessionId: String, callId: String) = "$sessionId\u0000$callId"

    /** 审批 allowed-once 后登记（无摘要的旧引擎调用不登记）。 */
    fun expect(sessionId: String, callId: String, tool: String, digest: String?, generation: Int, now: Long,
               consent: ApprovalIntent.ConsentBinding? = null, localDigest: String? = null) {
        if (sessionId.isEmpty() || callId.isEmpty() || digest.isNullOrBlank()) return
        if (map.size >= max) prune(now)
        map[key(sessionId, callId)] = ApprovalBinding(tool, digest, generation, now, consent, localDigest)
    }

    /**
     * 执行前核对：匹配 → null（放行并消费）；不匹配 → 模型可读的拒绝原因（`approval_mismatch`）。
     * 无绑定时 [requireBinding] 为真则拒绝（非 read 设备工具的零信任底线），否则放行
     * （read 工具与无审批链的规则 steps 不经 `approval.request`，无绑定属预期）。
     */
    fun verify(sessionId: String, callId: String, tool: String, digest: String?, generation: Int, now: Long,
               requireBinding: Boolean = false, localDigest: String? = null): String? {
        val bound = map.remove(key(sessionId, callId))
            ?: return if (requireBinding) "this capability has no approval binding; ask again." else null
        return when {
            bound.generation != generation -> "the approval belongs to an earlier engine run, so it no longer covers this call; ask again."
            bound.tool != tool -> "the approved tool was \"${bound.tool}\" but this call is \"$tool\"; the approved action is not what was requested to run."
            bound.at + ttlMs < now -> "the approval for this call expired; ask again."
            digest.isNullOrBlank() || digest != bound.digest -> "the call arguments differ from the ones the user approved; nothing was done. Ask again with the intended arguments."
            requireBinding && localDigest != null && bound.localDigest == null ->
                "the approval has no app-side argument binding; nothing was done. Ask again with the intended arguments."
            bound.localDigest != null && bound.localDigest != localDigest ->
                "the call arguments differ from the ones the user approved; nothing was done. Ask again with the intended arguments."
            else -> null
        }
    }

    /** 删除某会话的全部绑定（会话删除 / 取消 / 引擎代际结束）。 */
    fun forgetSession(sessionId: String) {
        val prefix = "$sessionId\u0000"
        map.keys.removeIf { it.startsWith(prefix) }
    }

    /** 测试/诊断：当前登记数。 */
    fun size(): Int = map.size

    private fun prune(now: Long) {
        map.entries.removeIf { it.value.at + ttlMs < now }
        if (map.size < max) return
        // 仍然超量：按时间从旧到新删到容量的四分之三，避免每次插入都扫描。
        val target = (max * 3) / 4
        map.entries.sortedBy { it.value.at }.take((map.size - target).coerceAtLeast(0)).forEach { map.remove(it.key, it.value) }
    }
}
