package pl.szybkatv.core

import pl.szybkatv.R
import pl.szybkatv.tr
import pl.szybkatv.trn

/** Rules for seeking and resuming films. */
object Seek {
    const val BACK = 10_000L
    const val FORWARD = 30_000L

    /** How much of a film stays in memory behind the current place: a step back, and a little for what plays before the key is released. */
    const val BEHIND = 12_000L
    /** How long a key is held before the film starts gliding. */
    const val HOLD = 400L
    /** How long a jump waits for another press before the server is asked. */
    const val WAIT = 450L
    /** Between frames shown while gliding, and how long to wait for one that does not come. */
    const val FRAME = 700L
    const val PATIENCE = 5_000L
    /** Closer than this the same frame is good enough. */
    const val NEAR = 3_000L

    /** The jump for one short press. */
    fun step(forward: Boolean) = if (forward) FORWARD else -BACK

    /** How many times faster than normal a key held for [ms] glides: starts gently, and after 5 s crosses the whole film in 15 s. */
    fun speed(ms: Long, duration: Long): Float {
        val top = (if (duration > 0) duration / 15_000f else 300f).coerceIn(SLOW, 600f)
        val x = (ms / 5_000f).coerceIn(0f, 1f)
        return SLOW + (top - SLOW) * x * x * (3 - 2 * x)
    }
    private const val SLOW = 30f

    fun target(from: Long, step: Long, duration: Long): Long {
        val end = if (duration > 0) maxOf(0, duration - 3_000) else Long.MAX_VALUE
        return (from + step).coerceIn(0, end)
    }

    /** Whether asking about resuming makes sense: over 30 s from the start and before the watched threshold. */
    fun canResume(pos: Long, dur: Long) = pos > 30_000 && !done(pos, dur)

    /** Watched: from 90% of the length, because few people watch the credits. Never without a known length. One threshold for films and episodes. */
    fun done(pos: Long, dur: Long) = dur > 0 && pos >= dur * 90 / 100

    /** "Zostały 22 min", "Zostało 5 min", "Została 1 min"; [inside] a line it starts with a small letter. */
    fun left(ms: Long, inside: Boolean = false): String =
        ((ms + 59_999) / 60_000).toInt().let { trn(R.plurals.left_min, it, it) }.let { t -> if (inside) t.replaceFirstChar { it.lowercase() } else t }

    fun daysAgo(then: Long, now: Long, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String {
        fun date(t: Long) = Math.floorDiv(t + zone.getOffset(t), 86_400_000L)
        return when (val d = date(now) - date(then)) { 0L -> tr(R.string.today_long); 1L -> tr(R.string.yesterday_low); else -> tr(R.string.days_ago, d) }
    }

    fun time(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}
