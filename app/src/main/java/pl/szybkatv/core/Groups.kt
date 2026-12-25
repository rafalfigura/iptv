package pl.szybkatv.core

/**
 * Which items are versions of the same thing; knows only groups of at least two. [order] holds the versions group after group,
 * each from the best one, and [start] where a group begins (with the end at the end). Plain arrays, because there are over a hundred thousand of them.
 */
class Groups private constructor(private val order: LongArray, private val start: IntArray) {
    constructor(members: List<LongArray>) : this(LongArray(members.sumOf { it.size }).also { all -> var n = 0; for (m in members) { m.copyInto(all, n); n += m.size } },
        IntArray(members.size + 1).also { for (g in members.indices) it[g + 1] = it[g] + members[g].size })

    private val ids: LongArray
    private val group = IntArray(order.size)
    private val rank = IntArray(order.size)

    init {
        // The item number and its place in one long, so that sorting needs no objects.
        val sorted = LongArray(order.size) { order[it] shl PLACE or it.toLong() }.apply { sort() }
        val of = IntArray(order.size)
        for (g in 0 until start.size - 1) for (n in start[g] until start[g + 1]) of[n] = g
        ids = LongArray(sorted.size) { sorted[it] shr PLACE }
        for (n in sorted.indices) { val at = (sorted[n] and (1L shl PLACE) - 1).toInt(); group[n] = of[at]; rank[n] = at - start[of[at]] }
    }

    val isEmpty get() = ids.isEmpty()

    /** Group number, or -1 when the item has a single version. */
    fun of(id: Long): Int = ids.binarySearch(id).let { if (it < 0) -1 else group[it] }

    /** All versions from the best one, including [id]. */
    fun versions(id: Long): LongArray = of(id).let { if (it < 0) longArrayOf(id) else order.copyOfRange(start[it], start[it + 1]) }

    /**
     * Keeps one version of each group, in the place of the first one. Picks the best of those present on [list],
     * so a language filter or a category never hides an item completely. [first] keeps the one that comes first.
     */
    fun merged(list: LongArray, first: Boolean = false): LongArray {
        if (isEmpty) return list
        val place = IntArray(start.size - 1) { -1 }
        val best = IntArray(start.size - 1)
        val out = LongArray(list.size)
        var n = 0
        for (id in list) {
            val at = ids.binarySearch(id)
            if (at < 0) { out[n++] = id; continue }
            val g = group[at]
            if (place[g] < 0) { place[g] = n; best[g] = rank[at]; out[n++] = id }
            else if (!first && rank[at] < best[g]) { best[g] = rank[at]; out[place[g]] = id }
        }
        return out.copyOf(n)
    }

    companion object {
        /** Bits for a place in [order]: sixteen million versions. */
        private const val PLACE = 24

        /** From items sorted by group and rank; [group] says where the next group begins. Groups of one are left out. */
        fun sorted(items: LongArray, group: LongArray): Groups {
            val order = LongArray(items.size); val start = IntArray(items.size / 2 + 1)
            var n = 0; var g = 0; var from = 0
            while (from < items.size) {
                var to = from + 1
                while (to < items.size && group[to] == group[from]) to++
                if (to - from > 1) { items.copyInto(order, n, from, to); n += to - from; start[++g] = n }
                from = to
            }
            return Groups(order.copyOf(n), start.copyOf(g + 1))
        }
    }
}
