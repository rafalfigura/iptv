package pl.szybkatv.core

import pl.szybkatv.R
import pl.szybkatv.tr

/** A broadcast the viewer wants to be told about. [key] is the channel; [at] is when to say it. */
data class Reminder(val key: String, val channel: String, val title: String, val start: Long, val stop: Long, val at: Long, /** The time came, but nobody could see it. */ val missed: Boolean = false) {
    /** The same title may be on many times, so the hour is a part of it. */
    val id get() = "$start:$key"
}

/** When to remind and in what words. */
object Reminding {
    const val LEAD = 2 * Timeline.MINUTE
    /** How far a broadcast may move in the guide and still be the same one. */
    private const val SHIFT = 3 * Timeline.HOUR

    /** Two minutes before; for something chosen even later, at the very start. */
    fun at(start: Long, now: Long) = if (start - LEAD > now) start - LEAD else start

    /** What to say now. [missed]: also what the viewer could not see earlier, as long as it is still on. */
    fun due(all: List<Reminder>, now: Long, missed: Boolean): Reminder? = all.filter { it.at <= now && now < it.stop && (missed || !it.missed) }.minByOrNull { it.start }

    /** The next moment to wake up; null when nothing waits. */
    fun next(all: List<Reminder>): Long? = all.filter { !it.missed }.minOfOrNull { it.at }

    /** After the guide has changed: the same title nearest to the old hour. A title that is gone keeps its hour, because a guide is often incomplete for a while. */
    fun moved(r: Reminder, day: List<Triple<String, Long, Long>>, now: Long): Reminder {
        if (r.missed || r.at <= now) return r
        // Search shows a title without its episode number.
        val title = Airings.base(r.title, Airings.UNKNOWN)
        val (_, start, stop) = day.filter { Airings.base(it.first, Airings.UNKNOWN) == title && it.second > now && Math.abs(it.second - r.start) <= SHIFT }.minByOrNull { Math.abs(it.second - r.start) } ?: return r
        return if (start == r.start) r.copy(stop = stop) else r.copy(start = start, stop = stop, at = at(start, now))
    }

    fun words(r: Reminder, now: Long): String {
        val left = r.start - now
        val on = -left / Timeline.MINUTE
        return if (left > 0) tr(R.string.in_minutes, (left + Timeline.MINUTE - 1) / Timeline.MINUTE) else if (on < 1) tr(R.string.starting_now) else tr(R.string.on_for, on)
    }
}
