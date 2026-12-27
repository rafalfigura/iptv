package pl.szybkatv

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import pl.szybkatv.core.*
import pl.szybkatv.core.Airings.Raw
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Words::class)
class AiringsTest {
    private val h = 3600_000L; private val m = 60_000L
    private val zone = TimeZone.getTimeZone("Europe/Warsaw")
    /** 2026-12-25 19:00 in Warsaw, a Friday. */
    private val now = 1_798_221_600_000L
    private fun raw(title: String, kind: Int, at: Long, station: String = "a", year: Int = 0, icon: String = "") = Raw(title, kind, year, icon, Showing(at, at + 2 * h, 1, station, station))

    @Test fun kinds() {
        fun k(vararg c: String, e: String = "", min: Long = 45) = Airings.kind(c.toList(), e, min)
        assertEquals(Kind.SERIES, k("serial kryminalny")); assertEquals(Kind.SERIES, k("telenowela")); assertEquals(Kind.SERIES, k("film", e = "E6"))
        assertEquals(Kind.MOVIE, k("film")); assertEquals(Kind.MOVIE, k("Film", "dramat")); assertEquals(Kind.MOVIE, k("komedia", min = 95))
        assertEquals(Airings.OTHER, k("magazyn sportowy")); assertEquals(Airings.OTHER, k("program rozrywkowy", e = "E3")); assertEquals(Airings.OTHER, k("sport"))
        assertEquals("a film in two parts", Kind.MOVIE, k("film historyczny", e = "E1/2", min = 190)); assertEquals(Kind.MOVIE, k("film", e = "E2-ost.", min = 115)); assertEquals(Kind.SERIES, k("film dokumentalny", e = "E2", min = 100))
        assertEquals(Airings.UNKNOWN, k()); assertEquals(Airings.UNKNOWN, k("komedia")); assertEquals(Kind.SERIES, k(e = "S1 E2"))
    }

    @Test fun baseTitles() {
        fun b(s: String) = Airings.base(s, Kind.SERIES)
        for (s in listOf("Ranczo odc. 12", "Ranczo (12)", "Ranczo, odcinek 5", "Ranczo S02E05", "Ranczo sezon 3", "Ranczo S2 E5", "\"Ranczo\"", "Ranczo (3/13)", "Ranczo s.X - odc. 198 \"Wesele\"", "Ranczo - odc. 3 Powrót")) assertEquals(s, "Ranczo", b(s))
        assertEquals("1920 Bitwa", b("1920 Bitwa")); assertEquals("Stacja 19", b("Stacja 19")); assertEquals("Ep. 5", b("Ep. 5"))
        for (s in listOf("Raport \"Wiadomości\"", "Serwis o 19.30", "The Six", "Vitamin E")) assertEquals(s, b(s))
        assertEquals("a cut-off quote", "Raport Wiadomości", b("Raport \"Wiadomości\\"))
        assertEquals("Rocky (2)", Airings.base("Rocky (2)", Kind.MOVIE))
    }

    @Test fun oneTitleIsOneResult() {
        val l = Airings.group(listOf(raw("Ranczo odc. 2", Kind.SERIES, now + 5 * h), raw("Ranczo odc. 1", Kind.SERIES, now + h), raw("RANCZO", 0, now + 9 * h, "b"), raw("Diuna", Kind.MOVIE, now + 2 * h, year = 2021)))
        assertEquals(listOf("Ranczo", "Diuna"), l.map { it.title }); assertEquals(3, l[0].showings.size); assertEquals(now + h, l[0].showings[0].start)
        assertEquals(l.size, l.map { it.id }.toSet().size); assertTrue(l.all { it.id < -10 })
    }

    @Test fun differentThingsStayApart() {
        fun n(vararg r: Raw) = Airings.group(r.toList()).size
        assertEquals(2, n(raw("Diuna", Kind.MOVIE, now, year = 1984), raw("Diuna", Kind.MOVIE, now + 3 * h, year = 2021)))
        assertEquals(1, n(raw("Diuna", Kind.MOVIE, now, year = 2020), raw("Diuna", Kind.MOVIE, now + 3 * h, year = 2021)))
        assertEquals(2, n(raw("Fargo", Kind.MOVIE, now), raw("Fargo", Kind.SERIES, now + 3 * h)))
        assertEquals(2, n(raw("Rocky 2", Kind.MOVIE, now), raw("Rocky 3", Kind.MOVIE, now + 3 * h)))
        assertEquals(1, n(raw("Chicago P.D. 11", Kind.SERIES, now), raw("Chicago P.D. 12", Kind.SERIES, now + 3 * h)))
        assertEquals(1, n(raw("Na Wspólnej", Kind.SERIES, now), raw("Na Wspólnej 16", 0, now + 3 * h)))
        assertEquals("Na Wspólnej", Airings.group(listOf(raw("Na Wspólnej 16", 0, now), raw("Na Wspólnej", Kind.SERIES, now + 3 * h))).single().title)
        assertEquals(2, n(raw("Rocky", Kind.MOVIE, now), raw("Rocky 2", 0, now + 3 * h)))
        assertEquals(2, n(raw("Stacja 19", Kind.SERIES, now), raw("Stacja", Kind.MOVIE, now + 3 * h)))
    }

    @Test fun sameBroadcastFromTwoGuides() {
        val a = Airings.group(listOf(raw("Diuna", 1, now + h), raw("Diuna", 1, now + h + 3 * m), raw("Diuna", 1, now + h, "b"), raw("Diuna", 1, now + 9 * h))).single()
        assertEquals(listOf("a", "b", "a"), a.showings.map { it.station })
    }

    @Test fun hoursAndDays() {
        fun t(start: Long, stop: Long = start + 2 * h) = Airings.time(Showing(start, stop, 1, "", ""), now, zone)
        assertEquals("teraz do 21:45", t(now - h, now + 2 * h + 45 * m)); assertEquals("dziś 20:00", t(now + h)); assertEquals("dziś 23:59", t(now + 5 * h - m))
        assertEquals("jutro 00:00", t(now + 5 * h)); assertEquals("niedziela 20:00", t(now + 49 * h)); assertEquals("czwartek 20:00", t(now + (6 * 24 + 1) * h)); assertEquals("1.01 20:00", t(now + (7 * 24 + 1) * h))
        // The night when clocks go forward has 23 hours.
        val spring = 1_774_717_200_000L // 2026-03-28 18:00
        assertEquals("jutro", Airings.day(spring + 6 * h, spring, zone)); assertEquals("jutro", Airings.day(spring + 28 * h, spring, zone)); assertEquals("poniedziałek", Airings.day(spring + 29 * h, spring, zone))
    }

    @Test fun helpFromOutside() {
        fun a(title: String, year: Int = 0, long: Long = 2 * h) = Airings.group(listOf(Raw(title, 0, year, "", Showing(now, now + long, 1, "a", "a")))).single()
        val dune = listOf(Airings.Work(listOf("Dune", "Diuna"), 2021, Kind.MOVIE))
        assertEquals(Kind.MOVIE, Airings.recognise(a("Diuna"), dune).kind); assertEquals(0, Airings.recognise(a("Diuna", 1984), dune).kind); assertEquals(0, Airings.recognise(a("Diuna", 0, h), dune).kind)
        assertEquals(0, Airings.recognise(a("Diuna"), dune + Airings.Work(listOf("Diuna"), 2000, Kind.SERIES)).kind); assertEquals(0, Airings.recognise(a("Diuna 2"), dune).kind)
        assertEquals("the selection stays", a("Diuna").id, Airings.recognise(a("Diuna"), dune).id)
    }
}
