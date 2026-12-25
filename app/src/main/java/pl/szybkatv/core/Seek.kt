package pl.szybkatv.core

/** Rules for seeking and resuming films. */
object Seek {
    const val BACK = 10_000L
    const val FORWARD = 30_000L

    /** The jump for a key held for [heldMs]; the longer, the bigger. */
    fun step(forward: Boolean, heldMs: Long): Long {
        val size = when {
            heldMs < 1_500 -> if (forward) FORWARD else BACK
            heldMs < 5_000 -> 60_000L
            else -> 300_000L
        }
        return if (forward) size else -size
    }

    fun target(from: Long, step: Long, duration: Long): Long {
        val end = if (duration > 0) maxOf(0, duration - 3_000) else Long.MAX_VALUE
        return (from + step).coerceIn(0, end)
    }

    /** Whether asking about resuming makes sense: over 30 s from the start and before the watched threshold. */
    fun canResume(pos: Long, dur: Long) = pos > 30_000 && !done(pos, dur)

    /** Watched: from 90% of the length, because few people watch the credits. Never without a known length. One threshold for films and episodes. */
    fun done(pos: Long, dur: Long) = dur > 0 && pos >= dur * 90 / 100

    /** "Zostały 22 min", "Zostało 5 min", "Została 1 min". */
    fun left(ms: Long): String {
        val n = (ms + 59_999) / 60_000
        val few = n % 10 in 2..4 && n % 100 !in 12..14
        return (if (n == 1L) "Została" else if (few) "Zostały" else "Zostało") + " $n min"
    }

    fun daysAgo(then: Long, now: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String {
        fun date(t: Long) = Math.floorDiv(t + zone.getOffset(t), 86_400_000L)
        return when (val d = date(now) - date(then)) { 0L -> "dzisiaj"; 1L -> "wczoraj"; else -> "$d dni temu" }
    }

    fun time(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}
