package pl.szybkatv.core

/**
 * What to load now and what later. A request disappears only when the tile got its picture, changed its content or the picture
 * certainly does not exist, so scrolling cannot lose it. Call from one thread.
 */
class ImageQueue<J : Any>(
    /** How many at once; may be changed on the fly. */ var slots: Int, /** The lower, the sooner; [NEVER] waits until the tile is back on screen. */ private val rank: (J) -> Int,
    private val start: (J) -> Unit, private val stop: (J) -> Unit, private val now: () -> Long,
) {
    /** Waiting requests and the moment before which trying makes no sense. */
    private val wanted = LinkedHashMap<J, Long>()
    private val running = LinkedHashSet<J>()
    val waiting get() = wanted.size
    val busy get() = running.size

    fun want(j: J) { wanted[j] = 0 }

    fun drop(j: J) { wanted.remove(j); if (j in running) stop(j) }

    /** Starts the most important ones; returns in how many milliseconds to look again, or -1. */
    fun pump(): Long {
        val at = now()
        for (j in running.toList()) if (rank(j) == NEVER) stop(j)
        if (wanted.isEmpty()) return -1
        val ready = wanted.entries.filter { it.value <= at }.map { it.key to rank(it.key) }.filter { it.second != NEVER }.sortedBy { it.second }
        for ((j, _) in ready.take((slots - running.size).coerceAtLeast(0))) { wanted.remove(j); running += j; start(j) }
        return wanted.values.filter { it > at }.minOrNull()?.let { it - at } ?: -1
    }

    /** End of an attempt; [again] is the time of the next one, and null closes the request. */
    fun done(j: J, again: Long?) { if (running.remove(j) && again != null) wanted[j] = again }

    /** The network is back: everything waiting for its turn may start at once. */
    fun retryAll() { for (j in wanted.keys.toList()) wanted[j] = 0 }

    companion object { const val NEVER = Int.MAX_VALUE }
}
