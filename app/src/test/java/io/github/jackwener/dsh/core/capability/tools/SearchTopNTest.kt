package io.github.jackwener.dsh.core.capability.tools

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 验收 §3.3：有界 top-N 在结果与截断上等价于全表排序，且批式/流式一致。 */
class SearchTopNTest {
    private val byScoreAsc = compareBy<Pair<String, Int>> { it.second }

    @Test fun boundedTopN_matchesFullSort() {
        val items = (0 until 5000).map { "f$it" to (it * 37 % 5000) }
        val limit = 25
        val expected = items.sortedWith(byScoreAsc).take(limit)
        val top = BoundedTopN(limit, byScoreAsc)
        top.offerAll(items)
        assertEquals(expected, top.sorted())
    }

    @Test fun boundedTopN_keepsLargestWhenRankDescending() {
        // 用 desc rank 模拟 "largest" 排序：最优 = 最大。
        val rank = compareByDescending<Pair<String, Int>> { it.second }
        val items = (0 until 1000).map { "f$it" to it }
        val top = BoundedTopN(10, rank)
        top.offerAll(items)
        assertEquals((999 downTo 990).map { "f$it" to it }, top.sorted())
    }

    @Test fun boundedTopN_fewerItemsThanLimitReturnsAllSorted() {
        val items = listOf("c" to 3, "a" to 1, "b" to 2)
        val top = BoundedTopN(10, byScoreAsc)
        items.forEach(top::offer)
        assertEquals(items.sortedWith(byScoreAsc), top.sorted())
    }

    @Test fun boundedTopN_limitOneKeepsBest() {
        val top = BoundedTopN(1, byScoreAsc)
        (100 downTo 0).forEach { top.offer("f$it" to it) }
        assertEquals(listOf("f0" to 0), top.sorted())
    }

    @Test fun boundedTopN_tiesKeepInsertionOrderLikeStableSort() {
        // 真实回归锁定：原实现用 Kotlin stable sort，rank 相等时保持插入顺序。
        // 全部 key 相同 + limit=3 → 必须返回前 3 个插入项；PriorityQueue 无序号时会在
        // tie 上乱序，导致 limit 边界选中不同文件（mtime 相同的文件很常见）。
        val items = listOf("a" to 5, "b" to 5, "c" to 5, "d" to 5, "e" to 5)
        val expected = items.sortedWith(byScoreAsc).take(3) // stable → a,b,c
        val top = BoundedTopN(3, byScoreAsc)
        top.offerAll(items)
        assertEquals(expected, top.sorted())
    }

    @Test fun boundedTopN_iterationOrderIndependent() {
        val items = (0 until 2000).map { "f$it" to (it * 7919 % 2000) }
        val limit = 50
        val expected = items.sortedWith(byScoreAsc).take(limit)
        val top = BoundedTopN(limit, byScoreAsc)
        items.asReversed().forEach(top::offer)
        assertEquals(expected, top.sorted())
        assertTrue(top.size <= limit)
    }
}
