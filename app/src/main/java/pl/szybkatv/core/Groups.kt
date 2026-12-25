package pl.szybkatv.core

/** Which items are versions of the same thing; knows only groups of at least two. Versions in a group are ordered from the best one. */
class Groups(private val members: List<LongArray>) {
    private val ids: LongArray
    private val group: IntArray
    private val rank: IntArray

    init {
        val all = members.indices.flatMap { g -> members[g].indices.map { r -> Triple(members[g][r], g, r) } }.sortedBy { it.first }
        ids = LongArray(all.size) { all[it].first }
        group = IntArray(all.size) { all[it].second }
        rank = IntArray(all.size) { all[it].third }
    }

    val isEmpty get() = ids.isEmpty()

    /** Group number, or -1 when the item has a single version. */
    fun of(id: Long): Int = ids.binarySearch(id).let { if (it < 0) -1 else group[it] }

    /** All versions from the best one, including [id]. */
    fun versions(id: Long): LongArray = of(id).let { if (it < 0) longArrayOf(id) else members[it] }

    /**
     * Keeps one version of each group, in the place of the first one. Picks the best of those present on [list],
     * so a language filter or a category never hides an item completely. [first] keeps the one that comes first.
     */
    fun merged(list: LongArray, first: Boolean = false): LongArray {
        if (isEmpty) return list
        val place = IntArray(members.size) { -1 }
        val best = IntArray(members.size)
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
}
