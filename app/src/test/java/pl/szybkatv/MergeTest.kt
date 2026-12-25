package pl.szybkatv

import org.junit.Assert.*
import org.junit.Test
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Merge
import pl.szybkatv.core.Merge.Entry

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
}
