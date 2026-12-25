package pl.szybkatv

import org.junit.Assert.*
import org.junit.Test
import pl.szybkatv.core.Timeline
import pl.szybkatv.core.Timeline.HOUR
import pl.szybkatv.core.Timeline.MINUTE
import pl.szybkatv.core.Timeline.Place
import pl.szybkatv.data.Programme
import java.util.TimeZone

class TimelineTest {
    private val t0 = 1_800_000_000_000L / HOUR * HOUR
    private val span = 2 * HOUR
    private val max = t0 + 36 * HOUR
    private fun p(name: String, from: Long, to: Long) = Programme(name, t0 + from * MINUTE, t0 + to * MINUTE)
    private fun row(vararg p: Programme) = Timeline.slots(p.toList(), t0, max)
    private fun names(r: List<Timeline.Slot>) = r.map { it.programme?.title ?: "-" }
    private fun name(r: List<Timeline.Slot>, at: Place) = r[Timeline.index(r, at.at)].programme?.title ?: "-"
    private fun Place.go(r: List<Timeline.Slot>, step: Int) = Timeline.move(r, this, step, span, t0, max)

    @Test fun rowsAreContinuous() {
        val r = row(p("b", 90, 120), p("a", -20, 60), p("c", 100, 150), p("zero", 200, 200))
        assertEquals(listOf("a", "-", "b", "c", "-"), names(r))
        assertEquals(t0 - 20 * MINUTE, r[0].start)
        for (n in 1 until r.size) assertEquals(r[n - 1].end, r[n].start)
        assertEquals(max, r.last().end)
    }

    @Test fun emptyChannelIsOneSlot() {
        val r = row()
        assertEquals(listOf("-"), names(r)); assertEquals(t0, r[0].start); assertEquals(max, r[0].end)
        var at = Place(t0, t0 + MINUTE)
        repeat(60) { at = at.go(r, 1) }
        assertEquals(max - span, at.view)
        repeat(60) { at = at.go(r, -1) }
        assertEquals(t0, at.view)
    }

    @Test fun shortProgrammesAreNeverSkipped() {
        val r = row(p("a", 0, 30), p("s1", 30, 31), p("s2", 31, 33), p("b", 33, 90))
        var at = Place(t0, t0 + 5 * MINUTE)
        val seen = ArrayList<String>()
        repeat(3) { at = at.go(r, 1); seen += name(r, at) }
        assertEquals(listOf("s1", "s2", "b"), seen)
        repeat(3) { at = at.go(r, -1); seen += name(r, at) }
        assertEquals(listOf("s2", "s1", "a"), seen.drop(3))
    }

    @Test fun everySlotIsReachableAndVisible() {
        val rnd = java.util.Random(7)
        repeat(200) {
            val list = ArrayList<Programme>(); var m = -40L
            while (m < 36 * 60) { val d = 1L + rnd.nextInt(240); if (rnd.nextInt(5) > 0) list += p("$m", m, m + d + rnd.nextInt(3) * 5); m += d }
            val r = Timeline.slots(list, t0, max)
            var at = Place(t0, t0 + MINUTE); val seen = LinkedHashSet<Int>()
            for (step in listOf(1, -1)) {
                seen.clear()
                repeat(400) {
                    val s = r[Timeline.index(r, at.at)]; seen += Timeline.index(r, at.at)
                    assertTrue(s.end > at.view && s.start < at.view + span)
                    assertTrue(at.view in t0..(max - span))
                    at = at.go(r, step)
                }
                assertEquals(r.size, seen.size)
            }
        }
    }

    @Test fun verticalKeepsTheHour() {
        val a = row(p("a1", 0, 60), p("a2", 60, 120)); val b = row(p("b1", 0, 45), p("b2", 45, 100), p("b3", 100, 200))
        val at = Timeline.vertical(Place(t0, t0 + 5 * MINUTE).go(a, 1), span)
        assertEquals("b2", name(b, at)); assertEquals("a2", name(a, Timeline.vertical(at, span)))
        assertEquals(t0 + HOUR, Timeline.vertical(Place(t0 + HOUR, t0), span).at)
    }

    @Test fun daysFollowTheWallClock() {
        val z = TimeZone.getTimeZone("Europe/Warsaw")
        fun utc(s: String) = java.time.Instant.parse(s).toEpochMilli()
        // On 28 March 2027 the day has 23 hours, on 31 October 2027 it has 25.
        val spring = utc("2027-03-27T19:00:00Z")
        assertEquals(utc("2027-03-27T23:00:00Z"), Timeline.day(spring, 1, 0, z))
        assertEquals(utc("2027-03-28T04:00:00Z"), Timeline.day(spring, 1, 6, z))
        assertEquals(23 * HOUR, Timeline.day(spring, 2, 0, z) - Timeline.day(spring, 1, 0, z))
        val autumn = utc("2027-10-30T18:00:00Z")
        assertEquals(25 * HOUR, Timeline.day(autumn, 2, 0, z) - Timeline.day(autumn, 1, 0, z))
        // A programme across midnight and across a clock change stays one segment.
        val m = Timeline.day(spring, 1, 0, z)
        val r = Timeline.slots(listOf(Programme("noc", m - HOUR, m + 4 * HOUR), Programme("rano", m + 4 * HOUR, m + 6 * HOUR)), m - 2 * HOUR, m + 6 * HOUR)
        assertEquals(listOf("-", "noc", "rano"), names(r))
    }

    @Test fun scrollsOnlyAtTheEdge() {
        assertEquals(0, Timeline.top(0, 3, 8, 50)); assertEquals(1, Timeline.top(0, 7, 8, 50))
        assertEquals(42, Timeline.top(0, 49, 8, 50)); assertEquals(0, Timeline.top(5, 0, 8, 50)); assertEquals(0, Timeline.top(3, 2, 8, 4))
    }
}
