package pl.szybkatv.core

/** Counts how much of the last 30 seconds the channel spent waiting for data. Over 10 seconds means this source cannot keep up. */
class Stall(private val window: Long = 30_000, private val limit: Long = 10_000) {
    private val waits = ArrayDeque<LongArray>()
    private var last = -1L

    fun reset() { waits.clear(); last = -1 }

    /** Call every moment; true when it is time to look for another source. */
    fun tick(waiting: Boolean, now: Long): Boolean {
        if (waiting && last >= 0) waits += longArrayOf(last, now)
        last = if (waiting) now else -1
        while (waits.isNotEmpty() && waits.first()[1] <= now - window) waits.removeFirst()
        return waits.sumOf { it[1] - maxOf(it[0], now - window) } > limit
    }
}
