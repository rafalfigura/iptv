package pl.szybkatv.core

/** When to refresh a playlist and when not to trust a new one. */
object Refresh {
    private const val MIN = 60_000L
    private const val HOUR = 60 * MIN
    /** Intervals after consecutive failed attempts. */
    private val PAUSE = longArrayOf(15 * MIN, HOUR, 4 * HOUR)

    /** [every] in hours, 0 = only manually; [updated] is the last successful refresh, [tried] the last failed attempt. */
    fun due(updated: Long, tried: Long, fails: Int, every: Int, now: Long): Boolean {
        // A playlist that has never loaded keeps trying in manual mode too.
        if (every <= 0 && updated > 0) return false
        // The box's clock sometimes goes back; a date in the future must not block refreshing.
        if (fails > 0 && tried <= now && now - tried < PAUSE[(fails - 1).coerceAtMost(PAUSE.size - 1)]) return false
        return updated == 0L || updated > now || now - updated >= every * HOUR
    }

    enum class Verdict { TAKE, HOLD }

    /** A playlist shorter by half usually means trouble at the provider. It is accepted manually, or when it is the same an hour later. */
    fun verdict(old: Int, new: Int, manual: Boolean, heldCount: Int, heldAt: Long, now: Long): Verdict = when {
        manual || new * 2 >= old -> Verdict.TAKE
        heldCount > 0 && now - heldAt >= HOUR - MIN && Math.abs(new - heldCount) * 5 <= heldCount -> Verdict.TAKE
        else -> Verdict.HOLD
    }
}
