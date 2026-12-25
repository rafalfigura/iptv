package pl.szybkatv.core

import pl.szybkatv.data.Programme
import java.util.Calendar
import java.util.TimeZone

/** Time and movement in the TV guide grid. Pure arithmetic on milliseconds, so a clock change moves nothing. */
object Timeline {
    const val MINUTE = 60_000L
    const val HALF = 30 * MINUTE
    const val HOUR = 60 * MINUTE

    /** A segment of a row; [programme] is empty where the programme is unknown. */
    class Slot(val start: Long, val end: Long, val programme: Programme?)

    /** The left edge of the view and the moment the selection stands on. */
    data class Place(val view: Long, val at: Long)

    fun floor(t: Long) = Math.floorDiv(t, HALF) * HALF
    fun ceil(t: Long) = -floor(-t)

    /**
     * A row without gaps or overlaps from [from] to [to]: the next programme cuts the previous one, and gaps are empty.
     * There is always at least one segment.
     */
    fun slots(list: List<Programme>, from: Long, to: Long): List<Slot> {
        val sorted = list.filter { it.end > it.start }.sortedBy { it.start }.distinctBy { it.start }
        val out = ArrayList<Slot>()
        var t = from
        for ((n, p) in sorted.withIndex()) {
            val start = maxOf(p.start, t)
            val end = minOf(p.end, sorted.getOrNull(n + 1)?.start ?: Long.MAX_VALUE)
            if (end <= from || start >= to || end <= start) continue
            if (start > t) out += Slot(t, start, null)
            // A start before the window stays true, so that one can scroll to it and label it.
            out += Slot(if (out.isEmpty()) minOf(p.start, start) else start, end, p)
            t = end
        }
        if (t < to) out += Slot(t, to, null)
        return out
    }

    fun index(slots: List<Slot>, at: Long): Int {
        var lo = 0; var hi = slots.size - 1
        while (lo < hi) { val m = (lo + hi + 1) / 2; if (slots[m].start <= at) lo = m else hi = m - 1 }
        return lo
    }

    /** A moment inside the segment, right after its visible start: up and down then reach whatever is on at the same time. */
    private fun inside(s: Slot, view: Long): Long {
        val a = maxOf(s.start, view).coerceAtMost(s.end - 1)
        return a + minOf(s.end - a, 10 * MINUTE) / 2
    }

    /** Right ([step] 1) or left (-1). A long segment first scrolls and only then gives way to its neighbour. */
    fun move(slots: List<Slot>, p: Place, step: Int, span: Long, min: Long, max: Long): Place {
        val n = index(slots, p.at)
        val s = slots[n]
        val last = maxOf(min, max - span)
        if (step > 0) {
            if (s.end > p.view + span) {
                val v = minOf(p.view + HOUR, last)
                return if (v <= p.view) p else Place(v, p.at.coerceIn(minOf(v, s.end - 1), s.end - 1))
            }
            val next = slots.getOrNull(n + 1) ?: return p
            val need = next.start + minOf(next.end - next.start, HOUR)
            val v = (if (need > p.view + span) ceil(need - span) else p.view).coerceIn(min, last)
            return Place(v, inside(next, v))
        }
        if (s.start < p.view) {
            val v = maxOf(p.view - HOUR, min)
            if (v < p.view) return Place(v, p.at.coerceAtMost(v + span - 1))
        }
        val before = slots.getOrNull(n - 1) ?: return p
        if (before.end <= min) return p
        val need = before.end - minOf(before.end - before.start, HOUR)
        val v = (if (need < p.view) floor(need) else p.view).coerceIn(min, last)
        return Place(v, inside(before, v))
    }

    /** Moving to another channel stays at the same hour, as long as it is visible. */
    fun vertical(p: Place, span: Long) = p.copy(at = p.at.coerceIn(p.view, p.view + span - 1))

    /** The given hour of the day [days] away from [now], counted by the wall clock. */
    fun day(now: Long, days: Int, hour: Int, zone: TimeZone = TimeZone.getDefault()): Long = Calendar.getInstance(zone).run {
        timeInMillis = now
        add(Calendar.DAY_OF_MONTH, days)
        set(Calendar.HOUR_OF_DAY, hour); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        timeInMillis
    }

    /** The first row on screen when [row] is selected: scrolls only at the edge. */
    fun top(top: Int, row: Int, visible: Int, count: Int): Int {
        val t = when { row < top + 1 -> row - 1; row > top + visible - 2 -> row - visible + 2; else -> top }
        return t.coerceIn(0, maxOf(0, count - visible))
    }
}
