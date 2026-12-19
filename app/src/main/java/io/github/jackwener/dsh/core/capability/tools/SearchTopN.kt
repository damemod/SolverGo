package io.github.jackwener.dsh.core.capability.tools

import java.util.PriorityQueue

/**
 * 有界 top-N 收集器：边遍历边保留排序最靠前的 [limit] 条，避免把整棵子树物化后再全表排序。
 *
 * 语义等价于 `items.sortedWith(rank).take(limit)`，但：
 * - 内存恒定 O(limit)（而不是 O(n)），配合调用方的早过滤/提前终止，遍历 2 万条无关条目也不会撑爆；
 * - 时间 O(n log limit)（而不是 O(n log n)）。
 *
 * [rank] 的比较结果与 `Comparator` 一致：`rank.compare(a, b) < 0` 表示 a 排在 b 前面（更优）。
 * 内部小顶堆按 rank 的逆序排列，堆顶恒为当前保留集合里"最差"的一条，新元素更优时替换堆顶。
 *
 * 稳定性：原实现用 Kotlin 的 `sortedWith`（stable sort），rank 相等时保持插入顺序。
 * 这里给每条记录附插入序号 [seq]，rank 相等时按 seq 升序（先插入的更优），从而与
 * `items.sortedWith(rank).take(limit)` 严格等价 —— 否则 PriorityQueue 在 tie 时的内部
 * swap 会打乱顺序，导致 limit 边界选中不同文件（mtime 相同很常见）。
 */
internal class BoundedTopN<T>(
    private val limit: Int,
    private val rank: Comparator<T>,
) {
    init { require(limit > 0) { "limit must be positive" } }

    private class Entry<T>(val item: T, val seq: Long)

    /** rank 相等时用插入序号补齐，模拟 stable sort。 */
    private val totalOrder = Comparator<Entry<T>> { a, b ->
        val c = rank.compare(a.item, b.item)
        if (c != 0) c else a.seq.compareTo(b.seq)
    }

    // reversed() 让堆顶 = 按 totalOrder 最差的一条。
    private val heap = PriorityQueue<Entry<T>>(limit, totalOrder.reversed())
    private var nextSeq = 0L

    val size: Int get() = heap.size

    fun offer(item: T) {
        val entry = Entry(item, nextSeq++)
        if (heap.size < limit) {
            heap.add(entry)
            return
        }
        val worst = heap.peek()
        if (worst != null && totalOrder.compare(entry, worst) < 0) {
            heap.poll()
            heap.add(entry)
        }
    }

    fun offerAll(items: Iterable<T>) { for (item in items) offer(item) }

    /** 按 totalOrder 升序（最优在前）返回当前保留的条目。 */
    fun sorted(): List<T> = heap.sortedWith(totalOrder).map { it.item }
}
