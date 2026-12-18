package io.github.jackwener.dsh.core.session

import java.util.HashMap

/**
 * G-1 allowed-once 并发消费状态机（规格的可执行表达；默认不合并，接线需签字）。
 *
 * 一手事实基线（solvergo-arch-merge @ a2af333）：
 *  - SessionStore.approvals 是按 requestKey 一一映射的 CompletableDeferred（SessionStore.kt:115）。
 *  - 冻结文档写的「同 unit 共享一个 deferred 广播」是错的：deferred 一旦 complete 就永久
 *    保持该 outcome，第二条同 unit 请求会拿到旧结果（无限复用），是 fail-open。
 *  - 正解：每请求各有自己的 deferred（由 SessionStore 持有并兑现），本表只承载
 *    「一次用户决策」的 unit 判定，返回谁该以什么 outcome 兑现；不 complete 任何 deferred。
 *
 * 安全边界（关键，勿删）：
 *  - [scopeKey] 由调用方提供，必须证明「这一组请求确实被同一次用户决策覆盖」。本类不硬编码
 *    tool 名：approval/request 的 params 只有 sessionId/toolName/callId/reason，没有批次 id，
 *    按 tool 名合并会让「同意写 A、搭车放行写 B」成为 fail-open（同 miku ConfirmationGate
 *    用 action+app+target+content+amount 绑定要防的错位）。在引擎提供批次 id 之前，调用方应传
 *    callId（每请求独立，不合并，运行时行为与现状完全一致）。开启按 scope 合并属 F-2 减摩擦，
 *    改默认档，需 G1 规格 §4 三项签字后方可接线。
 *  - dangerous 工具 [unitEligible]=false，永不并入 unit，各自弹卡。
 *  - AllowSession 不广播：它是选择者自己的「本会话始终允许」，广播会扩大授权面；广播给其他
 *    成员时降级为 AllowOnce（G1 规格 §4.1，改默认须签字）。
 *  - 只有 leader 卡能定 unit；follower 不弹卡、等待广播。
 *  - 最后一个成员离开即删 unit，下批重新弹卡——这是「本步骤内」的自然边界；换 App/超时/
 *    次数上限等失效阈值属默认档细化，需签字。
 *  - [invalidate] 只用于会话取消/引擎失联的 fail-closed 兜底；PENDING 成员按 Reject 兑现，
 *    绝不无限挂起，DECIDED 成员不重放。
 *
 * 线程安全：任务协程、卡片按钮、通知按钮、取消路径可能并发，所有读改写在同一把锁内。
 */
internal class ApprovalUnitTable {
    data class UnitKey(val sessionId: String, val scopeKey: String)

    private class Unit(
        val key: UnitKey,
        val leader: String,
        /** null = PENDING；非 null = DECIDED（一次性决策结果，广播值）。 */
        var decided: ApprovalOutcome? = null,
        val members: MutableSet<String> = HashSet(),
    )

    /** 请求到达时的处置：leader 弹卡，follower 不弹卡等广播，decided 直接兑现。 */
    sealed interface Arrival {
        data object Leader : Arrival
        data object Follower : Arrival
        data class Decided(val outcome: ApprovalOutcome) : Arrival
    }

    private val lock = Any()
    private val units = HashMap<UnitKey, Unit>()
    /** requestKey -> 其所属 unit 的键，便于 decide / depart / invalidate 定位。 */
    private val owner = HashMap<String, UnitKey>()

    /**
     * 请求进入弹卡判定前登记。[scopeKey] 必须已证明是同一决策覆盖的共同标识；[unitEligible]
     * 为 false（dangerous 工具）时不建 unit，直接作为 Leader 各自弹卡。
     */
    fun arrive(sessionId: String, scopeKey: String, requestKey: String, unitEligible: Boolean): Arrival = synchronized(lock) {
        if (!unitEligible) return@synchronized Arrival.Leader
        val key = UnitKey(sessionId, scopeKey)
        val unit = units[key]
        when {
            unit == null -> {
                val fresh = Unit(key, requestKey).also { it.members.add(requestKey) }
                units[key] = fresh
                owner[requestKey] = key
                Arrival.Leader
            }
            unit.decided != null -> Arrival.Decided(unit.decided!!)
            else -> {
                unit.members.add(requestKey)
                owner[requestKey] = key
                Arrival.Follower
            }
        }
    }

    /**
     * leader 卡被用户回答。把 unit 置 DECIDED，返回 followers（不含 leader）应兑现的
     * outcome。leader 自己由调用方用原始 outcome 兑现——AllowSession 只作用于选择者，
     * followers 降级为 AllowOnce。非 leader 或已 DECIDED 时调用不改变状态、返回空。
     */
    fun decide(requestKey: String, outcome: ApprovalOutcome): List<Pair<String, ApprovalOutcome>> = synchronized(lock) {
        val key = owner[requestKey] ?: return@synchronized emptyList()
        val unit = units[key] ?: return@synchronized emptyList()
        if (unit.leader != requestKey || unit.decided != null) return@synchronized emptyList()
        val broadcast = if (outcome == ApprovalOutcome.AllowSession) ApprovalOutcome.AllowOnce else outcome
        unit.decided = broadcast
        unit.members.filter { it != requestKey }.map { it to broadcast }
    }

    /**
     * 请求离开（deferred 已兑现或取消）。返回需要兜底兑现的成员（fail-closed）。
     *  - 最后一个成员离开：删 unit，下批重新弹卡。
     *  - leader 在 PENDING 时离开：其余成员无人可答复，全部按 Reject 兜底，绝不无限挂起。
     */
    fun depart(requestKey: String): List<Pair<String, ApprovalOutcome>> = synchronized(lock) {
        val key = owner.remove(requestKey) ?: return@synchronized emptyList()
        val unit = units[key] ?: return@synchronized emptyList()
        val wasLeader = unit.leader == requestKey
        unit.members.remove(requestKey)
        when {
            unit.members.isEmpty() -> {
                units.remove(key)
                emptyList()
            }
            wasLeader && unit.decided == null -> {
                // leader 走了、决策还没落：剩余成员全部 Reject，unit 作废。
                units.remove(key)
                unit.members.forEach { owner.remove(it) }
                unit.members.map { it to ApprovalOutcome.Reject }
            }
            else -> emptyList()
        }
    }

    /**
     * 会话取消 / 引擎失联：失效该会话全部 unit，PENDING 成员以 Reject 兜底（fail-closed，
     * 绝不无限挂起）；DECIDED 成员已广播，不重放。
     */
    fun invalidate(sessionId: String): List<Pair<String, ApprovalOutcome>> = synchronized(lock) {
        val result = mutableListOf<Pair<String, ApprovalOutcome>>()
        val keys = units.keys.filter { it.sessionId == sessionId }
        for (key in keys) {
            val unit = units.remove(key) ?: continue
            unit.members.forEach { owner.remove(it) }
            if (unit.decided == null) result += unit.members.map { it to ApprovalOutcome.Reject }
        }
        result
    }

    /** 仅测试与自查用：当前活跃 unit 数。 */
    internal fun size(): Int = synchronized(lock) { units.size }
}
