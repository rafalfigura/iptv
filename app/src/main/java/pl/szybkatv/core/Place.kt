package pl.szybkatv.core

/**
 * Numbers of items grow in the provider's order. After a refresh most items keep their number, and new or moved ones
 * get a free number between their neighbours, so there is no need to write the whole playlist again.
 */
object Place {
    /** The distance between the numbers of neighbours, so that new items fit in between. */
    const val STEP = 256L

    /** [old] has the present number of every item in the new order, 0 for a new one. The result lies between [low] and [high], both excluded; null when there is no room. */
    fun ids(old: LongArray, low: Long, high: Long): LongArray? {
        val out = kept(old)
        var from = 0
        while (from < out.size) {
            if (out[from] != 0L) { from++; continue }
            var to = from
            fun left() = if (from == 0) low else out[from - 1]
            fun right() = if (to == out.size) high else out[to]
            while (to < out.size && out[to] == 0L) to++
            // Where it is too tight, the neighbours get new numbers too, only as many as needed.
            while (right() - left() <= to - from) { if (to < out.size) { to++; while (to < out.size && out[to] == 0L) to++ } else if (from > 0) from-- else return null }
            val n = (to - from).toLong(); val left = left(); val right = right()
            for (i in 0 until n) out[from + i.toInt()] = when {
                to == out.size && right - left > (n + 1) * STEP -> left + (i + 1) * STEP
                from == 0 && right - left > (n + 1) * STEP -> right - (n - i) * STEP
                else -> left + (i + 1) * ((right - left) / (n + 1))
            }
            from = to
        }
        return out
    }

    /** The longest part of [old] that is already in order; zeros in place of the rest. */
    fun kept(old: LongArray): LongArray {
        // tail[n] is the place of the smallest number that ends an ordered part of length n + 1.
        val tail = IntArray(old.size); val before = IntArray(old.size) { -1 }
        var length = 0
        for (i in old.indices) {
            if (old[i] == 0L) continue
            var a = 0; var b = length
            while (a < b) { val m = (a + b) ushr 1; if (old[tail[m]] < old[i]) a = m + 1 else b = m }
            if (a > 0) before[i] = tail[a - 1]
            tail[a] = i
            if (a == length) length++
        }
        val out = LongArray(old.size)
        var i = if (length == 0) -1 else tail[length - 1]
        while (i >= 0) { out[i] = old[i]; i = before[i] }
        return out
    }
}
