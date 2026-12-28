package io.github.jackwener.dsh.core.session

import java.util.HashMap

/**
 * Concurrent approval-consumption state machine: identical pending calls share one user decision
 * while each request keeps its own deferred.
 *
 * Each request owns its deferred in SessionStore; this table only carries the "one user decision"
 * verdict and never completes a deferred. Sharing a deferred would replay an old outcome forever.
 *
 * Safety invariants (do not remove):
 *  - [scopeKey] is supplied by the caller and must prove one decision covers the group. The request
 *    carries no batch id, so merging by tool name alone would let a second call ride on the first
 *    verdict. The wired scope binds tool, exact arguments and foreground app; each request still
 *    binds its own callId at the execution point.
 *  - [unitEligible]=false keeps dangerous/outward/non-delegable calls on separate cards.
 *  - AllowSession is never broadcast: followers receive AllowOnce instead.
 *  - Only the leader card decides a unit; followers wait for the broadcast on their own deferred.
 *  - [invalidate] is the fail-closed fallback on session cancel or engine loss: pending members are
 *    rejected instead of hanging; decided members are never replayed.
 *
 * All reads and writes happen under one lock because task coroutines, card buttons, notification
 * buttons and cancellation can race.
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
        // One card answer mints at most one grant: followers of "always allow" and of the
        // task-scoped "this kind for the task" are allowed once, never granted on the leader's scope.
        val broadcast = when (outcome) {
            ApprovalOutcome.AllowSession, ApprovalOutcome.IntentGrant -> ApprovalOutcome.AllowOnce
            else -> outcome
        }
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
