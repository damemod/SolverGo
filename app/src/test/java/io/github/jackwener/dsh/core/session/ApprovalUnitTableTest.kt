package io.github.jackwener.dsh.core.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * G-1 allowed-once 并发消费状态机的高风险不变量。
 *
 * 退回到冻结文档的「共享单个 deferred 广播」写法，这些测试会真红：
 *  - 第二条同 unit 请求会拿到 leader 已 complete 的旧 outcome（无限复用 / 误拒）；
 *  - 或按 tool 名合并导致「同意写 A、放行写 B」的 fail-open。
 */
class ApprovalUnitTableTest {

    @Test fun `first request leads and same-scope follower waits without a new card`() {
        val table = ApprovalUnitTable()
        assertEquals(ApprovalUnitTable.Arrival.Leader, table.arrive("s", "scope", "r1", true))
        assertEquals(ApprovalUnitTable.Arrival.Follower, table.arrive("s", "scope", "r2", true))
        assertEquals(ApprovalUnitTable.Arrival.Follower, table.arrive("s", "scope", "r3", true))
        // 决策前不得给任何 follower 结果：它们必须挂着等广播，而不是复用 leader 的 deferred。
        assertEquals(emptyList<Pair<String, ApprovalOutcome>>(), table.decide("r2", ApprovalOutcome.AllowOnce))
    }

    @Test fun `one decision yields one outcome per follower and leader keeps its own`() {
        val table = ApprovalUnitTable()
        table.arrive("s", "scope", "leader", true)
        table.arrive("s", "scope", "f1", true)
        table.arrive("s", "scope", "f2", true)
        val broadcast = table.decide("leader", ApprovalOutcome.AllowOnce)
        // 每条 follower 各得一条 outcome，由调用方分别 complete 自己的 deferred。
        assertEquals(setOf("f1" to ApprovalOutcome.AllowOnce, "f2" to ApprovalOutcome.AllowOnce), broadcast.toSet())
        assertEquals(2, broadcast.size)
        // leader 自己不在广播里：它用原始 outcome 自行兑现。
        assertTrue(broadcast.none { it.first == "leader" })
    }

    @Test fun `decided unit hands the outcome to a late arrival without broadcasting twice`() {
        val table = ApprovalUnitTable()
        table.arrive("s", "scope", "leader", true)
        table.arrive("s", "scope", "f1", true)
        table.decide("leader", ApprovalOutcome.AllowOnce)
        // 同 unit 已决策后到达：直接按 outcome 兑现，不再插队、不新增卡片。
        assertEquals(
            ApprovalUnitTable.Arrival.Decided(ApprovalOutcome.AllowOnce),
            table.arrive("s", "scope", "late", true),
        )
        // 重复 decide 无效：旧决策不得被改写或二次广播（防无限复用）。
        assertEquals(emptyList<Pair<String, ApprovalOutcome>>(), table.decide("leader", ApprovalOutcome.Reject))
    }

    @Test fun `allow-session never broadens a follower grant`() {
        val table = ApprovalUnitTable()
        table.arrive("s", "scope", "leader", true)
        table.arrive("s", "scope", "f1", true)
        val broadcast = table.decide("leader", ApprovalOutcome.AllowSession)
        // 选择者的「本会话始终允许」只作用于它自己；跟随者只拿到一次性允许。
        assertEquals(listOf("f1" to ApprovalOutcome.AllowOnce), broadcast)
    }

    @Test fun `different scopes never merge so approving A cannot pass B`() {
        val table = ApprovalUnitTable()
        assertEquals(ApprovalUnitTable.Arrival.Leader, table.arrive("s", "write-A", "a", true))
        assertEquals(ApprovalUnitTable.Arrival.Leader, table.arrive("s", "write-B", "b", true))
        // 每个 scope 独立决策，互不搭车。
        assertEquals(listOf("a2" to ApprovalOutcome.AllowOnce), run {
            table.arrive("s", "write-A", "a2", true)
            table.decide("a", ApprovalOutcome.AllowOnce)
        })
        assertEquals(emptyList<Pair<String, ApprovalOutcome>>(), table.decide("b", ApprovalOutcome.AllowOnce).also {
            // b 没有 follower，独立成组；a 的决策不得影响 b。
        })
    }

    @Test fun `dangerous tool never joins a unit`() {
        val table = ApprovalUnitTable()
        assertEquals(ApprovalUnitTable.Arrival.Leader, table.arrive("s", "danger", "d1", false))
        assertEquals(ApprovalUnitTable.Arrival.Leader, table.arrive("s", "danger", "d2", false))
        // dangerous 不建 unit，decide 无从广播，各自独立弹卡。
        assertEquals(emptyList<Pair<String, ApprovalOutcome>>(), table.decide("d1", ApprovalOutcome.AllowOnce))
    }

    @Test fun `cancel rejects every pending member exactly once and never replays a decision`() {
        val table = ApprovalUnitTable()
        table.arrive("s", "scope", "leader", true)
        table.arrive("s", "scope", "f1", true)
        table.arrive("s", "other", "g1", true)
        val rejected = table.invalidate("s").toSet()
        // 两个未决 unit 的所有成员都 fail-closed 兜底 Reject。
        assertEquals(
            setOf("leader" to ApprovalOutcome.Reject, "f1" to ApprovalOutcome.Reject, "g1" to ApprovalOutcome.Reject),
            rejected,
        )
        assertEquals(emptyList<Pair<String, ApprovalOutcome>>(), table.invalidate("s"))
        // 失效后同 scope 重新到达，必须是新 leader 重新弹卡，而不是拿到旧结果。
        assertEquals(ApprovalUnitTable.Arrival.Leader, table.arrive("s", "scope", "fresh", true))
    }

    @Test fun `unit is removed after its last member leaves`() {
        val table = ApprovalUnitTable()
        table.arrive("s", "scope", "r1", true)
        assertEquals(emptyList<Pair<String, ApprovalOutcome>>(), table.depart("r1"))
        assertEquals(0, table.size())
        // 全组已散：下一次请求重新成为 leader，不复用已结束 unit 的决策。
        assertEquals(ApprovalUnitTable.Arrival.Leader, table.arrive("s", "scope", "r2", true))
    }

    @Test fun `leader leaving while pending rejects followers so none hangs forever`() {
        val table = ApprovalUnitTable()
        table.arrive("s", "scope", "leader", true)
        table.arrive("s", "scope", "f1", true)
        table.arrive("s", "scope", "f2", true)
        // leader 在答复前离开（单 RPC 取消 / 会话中断）：其余成员无卡可答，必须 Reject 兜底。
        assertEquals(
            setOf("f1" to ApprovalOutcome.Reject, "f2" to ApprovalOutcome.Reject),
            table.depart("leader").toSet(),
        )
        assertEquals(0, table.size())
        // 同 scope 再来，重新成为 leader，不继承已作废的 unit。
        assertEquals(ApprovalUnitTable.Arrival.Leader, table.arrive("s", "scope", "fresh", true))
    }

    @Test fun `leader leaving after decision does not replay the broadcast`() {
        val table = ApprovalUnitTable()
        table.arrive("s", "scope", "leader", true)
        table.arrive("s", "scope", "f1", true)
        table.decide("leader", ApprovalOutcome.AllowOnce)
        // 已决策：leader 离开不产生任何兜底（follower 已收到广播），不重放。
        assertEquals(emptyList<Pair<String, ApprovalOutcome>>(), table.depart("leader"))
    }

    @Test fun `invalidate only touches the given session`() {
        val table = ApprovalUnitTable()
        table.arrive("s1", "scope", "a1", true)
        table.arrive("s2", "scope", "b1", true)
        table.arrive("s2", "scope", "b2", true) // b2 是 s2 的 follower
        assertEquals(listOf("a1" to ApprovalOutcome.Reject), table.invalidate("s1"))
        // s2 未受影响：其 leader 仍可决策，广播照常发给 follower。
        assertEquals(listOf("b2" to ApprovalOutcome.AllowOnce), table.decide("b1", ApprovalOutcome.AllowOnce))
    }
}
