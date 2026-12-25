package pl.szybkatv.core

object Mix {
    /** Interleaves lists one element at a time; when one ends, the rest goes on. */
    fun interleave(lists: List<LongArray>): LongArray {
        val out = LongArray(lists.sumOf { it.size })
        var n = 0
        for (row in 0 until (lists.maxOfOrNull { it.size } ?: 0)) for (l in lists) if (row < l.size) out[n++] = l[row]
        return out
    }
}
