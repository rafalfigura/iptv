package pl.szybkatv

import org.junit.Assert.*
import org.junit.Test
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Merge
import pl.szybkatv.core.Merge.Entry
import pl.szybkatv.core.Names

class MergeTest {
    private var n = 0L
    /** As in an import: the raw name first goes through [pl.szybkatv.core.Names.parse]. */
    private fun e(raw: String, kind: Int) = pl.szybkatv.core.Names.parse(raw, kind).let { Entry(++n, kind, it.name, it.region, it.quality, it.year) }
    private fun groups(kind: Int, vararg raw: String) = Merge.keys(raw.map { e(it, kind) }).values.toSet().size
    private fun one(kind: Int, vararg raw: String) = assertEquals(raw.toList().toString(), 1, groups(kind, *raw))
    private fun apart(kind: Int, vararg raw: String) = assertEquals(raw.toList().toString(), raw.size, groups(kind, *raw))

    @Test fun films() {
        one(Kind.MOVIE, "PL | Diuna (2021) FHD", "Diuna (2021) 4K", "EN | Diuna - 2021")
        one(Kind.MOVIE, "Rocky II (1979)", "Rocky 2 (1979)")
    }
    @Test fun filmsThatMustStayApart() {
        apart(Kind.MOVIE, "Diuna (2021)", "Diuna (1984)", "Diuna")
        apart(Kind.MOVIE, "Królowa Śniegu", "Królowa Śniegu (2012)")
        apart(Kind.MOVIE, "Rocky (1976)", "Rocky 2 (1979)")
        apart(Kind.MOVIE, "To (2017)", "To: Rozdział 2 (2019)")
        val same = Merge.keys(listOf(e("Fargo (1996)", Kind.MOVIE), e("Fargo (1996)", Kind.SERIES)))
        assertEquals(2, same.values.toSet().size)
    }
    @Test fun numbersDecide() {
        fun v(id: Long, n: Int) = Entry(id, Kind.MOVIE, "Val", "", 0, 2021, number = n)
        assertEquals(1, Merge.keys(listOf(v(1, 5), v(2, 5), v(3, 0))).values.toSet().size)
        assertEquals(3, Merge.keys(listOf(v(1, 5), v(2, 6), v(3, 0), v(4, 6))).values.toSet().size)
    }
    @Test fun channels() {
        one(Kind.LIVE, "PL | TVN HD", "PL: TVN FHD", "PL | TVN")
        one(Kind.LIVE, "PL | Polsat [Geo-blocked]", "PL | Polsat")
    }
    @Test fun channelsThatMustStayApart() {
        apart(Kind.LIVE, "PL | TVN", "PL | TVN +1", "PL | TVN 1", "PL | TVN 7")
        apart(Kind.LIVE, "PL | Canal+", "PL | Canal", "PL | Canal+ 1", "PL | Canal 1")
        apart(Kind.LIVE, "PL | Eurosport 1", "DE | Eurosport 1", "PL | Eurosport 2", "PL | Eurosport")
        apart(Kind.LIVE, "PL | Polsat News", "PL | Polsat News 2", "PL | Polsat")
    }
    @Test fun bestVersion() {
        fun v(id: Long, r: String, q: Int) = Entry(id, Kind.MOVIE, "x", r, q, 0)
        val all = listOf(v(1, "DE", 4), v(2, "EN", 3), v(3, "PL", 2), v(4, "PL", 4))
        assertEquals(listOf(4L, 3L, 2L, 1L), Merge.order(all).map { it.id })
        assertEquals(listOf(3L, 4L), Merge.order(all, playable = 3).map { it.id }.take(2))
        assertEquals(1L, Merge.order(all, chosen = 1).first().id)
    }

    /** Some providers drop the letter "ó" altogether. */
    @Test fun lostLetters() {
        one(Kind.MOVIE, "Aksamitny królik (2023)", "PL - AKSAMITNY KRLIK (2023)")
        one(Kind.MOVIE, "Król Artur (2004)", "Krol Artur (2004)", "KRL ARTUR (2004)")
        one(Kind.SERIES, "Ósemka (2023)", "PL - SEMKA (2023)")
        // No year, another year, another kind of item, or a title that is a word of its own.
        apart(Kind.MOVIE, "Zabójca", "ZABJCA"); apart(Kind.MOVIE, "Zabójca (2007)", "ZABJCA (2022)")
        apart(Kind.MOVIE, "Góra śmierci (2021)", "Gra śmierci (2021)")
        apart(Kind.LIVE, "PL | Pókaż TV", "PL | Pkaż TV")
        // Two whole titles fit, so it is not known which one it is.
        apart(Kind.MOVIE, "Rój (2020)", "Rjó (2020)", "RJ (2020)")
    }
    @Test fun lostLettersAndNumbers() {
        fun v(id: Long, name: String, n: Int) = Entry(id, Kind.MOVIE, name, "", 0, 2021, number = n)
        fun n(vararg e: Entry) = Merge.keys(e.toList()).values.toSet().size
        assertEquals(1, n(v(1, "Królik", 5), v(2, "Krlik", 5))); assertEquals(2, n(v(1, "Królik", 5), v(2, "Krlik", 6)))
        assertEquals(1, n(v(1, "Królik", 5), v(2, "Krlik", 0))); assertEquals(3, n(v(1, "Królik", 5), v(2, "Królik", 6), v(3, "Krlik", 0)))
    }

    /** With full names, as they are read from the database; the category gives the language of names without a label. */
    private fun full(raw: String, category: String = "", number: Int = 0, cat: Long = ++n, kind: Int = Kind.MOVIE) = Names.parse(raw, kind, Names.category(category)).let { Entry(++n, kind, it.name, it.region, it.quality, it.year, cat, Names.bare(raw), number) }
    private fun count(vararg e: Entry) = Merge.keys(e.toList()).values.toSet().size

    /** Providers that write titles in capitals usually put a language label before them. */
    @Test fun capitalsAndLabels() {
        assertEquals(1, count(full("DIUNA (2021)"), full("Diuna (2021)")))
        assertEquals(1, count(full("PL - DIUNA (2021)"), full("Diuna (2021)", "PL | Filmy")))
        assertEquals(1, count(full("PL - ŻÓŁTY ŁABĘDŹ (2021)"), full("Żółty łabędź (2021)", "PL | Filmy"), full("4K-PL | Żółty Łabędź - 2021")))
        assertEquals(1, count(full("PL - DIUNA (2021)"), full("Diuna (2021)"))) // no language, but only one to choose from
        assertEquals(1, count(full("PL - DIUNA (2021)", number = 5), full("Diuna (2021)", "PL | Filmy")))
        assertEquals(1, count(full("PL - DIUNA (2021)", cat = 1), full("Diuna (2021)", "PL", cat = 1), full("diuna (2021)", "PL", cat = 2)))
        assertEquals(1, count(full("PL - OSADA (2021)", kind = Kind.SERIES), full("Osada (2021)", "PL | Seriale", kind = Kind.SERIES)))
    }
    @Test fun capitalsThatMustStayApart() {
        assertEquals(2, count(full("PL - DIUNA (2021)"), full("EN - Diuna (2021)")))
        assertEquals(3, count(full("PL - DIUNA (2021)"), full("EN - Diuna (2021)"), full("Diuna (2021)"))) // it is not known which one it joins
        assertEquals(2, count(full("PL - DIUNA (2021)"), full("Diuna (1984)", "PL | Filmy")))
        assertEquals(2, count(full("PL - DIUNA (2021)", number = 5), full("Diuna (2021)", "PL | Filmy", number = 6)))
        assertEquals(2, count(full("PL - MORZE (2021)"), full("Może (2021)", "PL | Filmy")))
    }
    /** A choice made by hand is stored under the key, so names that were together before keep it. */
    @Test fun choiceKeepsItsKey() {
        val a = full("PL | Diuna (2021) FHD"); val b = full("EN | Diuna (2021)"); val c = full("PL | Diuna (2021) 4K")
        assertEquals("1:diona:2021|pl diuna 2021", Merge.keys(listOf(a, b, c)).getValue(c.id))
    }
}
