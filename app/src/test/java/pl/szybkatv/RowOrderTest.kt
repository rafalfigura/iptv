package pl.szybkatv

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import pl.szybkatv.core.Kind
import pl.szybkatv.core.RowOrder
import pl.szybkatv.data.*
import java.io.File

class RowOrderTest {
    private val n = listOf("recent", "fav", "today", "added", "0:A", "0:B", "1:C")

    @Test fun ownPinsAndNew() {
        assertEquals(n, RowOrder.order(n, null, emptyList()))
        assertEquals(listOf("recent", "fav", "today", "1:C", "0:B", "added", "0:A"), RowOrder.order(n, null, listOf("1:C", "0:B", "9:brak")))
        // A new category and a row outside the saved order go to the end, and a fixed row to the top.
        assertEquals(listOf("today", "1:C", "recent", "fav", "0:A", "added", "0:B"), RowOrder.order(n, listOf("1:C", "recent", "0:X", "fav", "0:A"), emptyList()))
        assertEquals(listOf("0:B", "recent", "0:A"), RowOrder.order(listOf("recent", "0:A", "0:B"), listOf("0:B", "recent", "0:A"), emptyList()))
        assertEquals(n, RowOrder.order(n + "0:A", null, emptyList())) // the same category from two playlists
    }

    @Test fun missingCategoriesKeepTheirPlace() {
        assertEquals(listOf("b", "a", "x", "c"), RowOrder.merge(listOf("b", "a", "c"), listOf("a", "x", "b", "c")))
        assertEquals(listOf("x", "y", "a"), RowOrder.merge(listOf("a"), listOf("x", "y", "a")))
        assertEquals(listOf("a"), RowOrder.merge(listOf("a"), emptyList()))
    }

    @Test fun watchRowPlace() {
        val up = listOf("watch") + n; val low = listOf("recent", "fav", "watch", "today", "added", "0:A", "0:B", "1:C")
        assertEquals(up, RowOrder.order(up, null, emptyList())); assertEquals(low, RowOrder.order(low, null, emptyList()))
        // A custom order from before this row, or with another row moved, does not pin "To watch".
        val own = RowOrder.own(listOf("1:C") + (up - "1:C"), emptyList(), moved = false); assertFalse("watch" in own)
        assertEquals("watch", RowOrder.order(up, own, emptyList())[0])
        assertEquals(listOf("1:C", "recent", "fav", "watch"), RowOrder.order(low, own, emptyList()).take(4))
        // Moved by hand, it stays in its place, also when something else is moved later.
        val set = RowOrder.own(n + "watch", own, moved = true); assertEquals("watch", RowOrder.order(up, set, emptyList()).last())
        assertTrue("watch" in RowOrder.own(n + "watch", set, moved = false))
        assertEquals(listOf("watch", "recent", "fav", "today", "1:C"), RowOrder.order(up, null, listOf("1:C")).take(5))
    }

    @Test fun holdingGetsFaster() { assertEquals(listOf(1, 1, 2, 5), listOf(0, 4, 5, 15).map(RowOrder::step)); assertEquals(listOf(1, 4, 2, 5, 3), RowOrder.mix(listOf(listOf(1, 2, 3), listOf(4, 5)))) }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class HomeRowsTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db = Db(context)
    private val settings = Settings(context)
    private val id = db.addSource("t", false, "file:t.m3u", "", "", "")
    private fun q(kind: Int = Query.ANY) = Query(kind, Query.ALL, emptySet(), 0, 0, false)
    private fun import(vararg n: String) {
        File(Source.dir(context).apply { mkdirs() }, "t.m3u").writeText("#EXTM3U\n" + n.joinToString("") { s ->
            val (g, name) = s.split("/"); val film = g.startsWith("Kino") || g.startsWith("Film")
            "#EXTINF:-1 group-title=\"$g\",$name\nhttp://h/${if (film) "movie/" else ""}${name.replace(' ', '_')}.${if (film) "mp4" else "ts"}\n" })
        Importer(context, db) {}.run(db.source(id)!!)
    }
    private fun names(kind: Int = Query.ANY) = Home.entries(db, settings, q(kind)).filter { it.category != null }.map { it.name }

    @Test fun modesLimitAndOwnOrderSurviveRefresh() {
        import("Zulu/Kanal 1", "Zulu/Kanal 2", "Alfa/Kanal 3", "Polska/PL: Kanal 4", "Filmy B/Film Jeden (2001)", "Kino A/Film Dwa (2002)", "Kino A/Film Trzy (2003)")
        settings.setRowMode(Query.ANY, RowOrder.NAME); assertEquals(listOf("Alfa", "Filmy B", "Kino A", "Polska", "Zulu"), names())
        settings.setRowMode(Query.ANY, RowOrder.LIST); assertEquals(listOf("Zulu", "Filmy B", "Alfa", "Kino A", "Polska"), names())
        settings.setRowMode(Query.ANY, RowOrder.USED); assertEquals("polskie najpierw", "Polska", names()[0])
        val film = db.items(db.ids(q(Kind.MOVIE)).toList()).first { it.name == "Film Jeden" }; db.markPlayed(film.key)
        assertEquals("Filmy B", names()[0])
        settings.rowLimit = 2; assertEquals(2, names().size); settings.rowLimit = 0

        val keys = Home.entries(db, settings, q()).map { it.key }
        assertEquals(listOf("recent", "fav", "watch", "today"), keys.take(4))
        settings.setRowOwn(Query.ANY, listOf("0:Zulu") + (keys - "0:Zulu")); settings.setRowMode(Query.ANY, RowOrder.OWN)
        assertEquals("Zulu", Home.entries(db, settings, q())[0].name)
        // The provider added a category and took one away for a while.
        import("Nowa/Kanal 9", "Alfa/Kanal 3", "Zulu/Kanal 1", "Filmy B/Film Jeden (2001)", "Kino A/Film Dwa (2002)")
        assertEquals("Zulu", Home.entries(db, settings, q())[0].name); assertEquals("Nowa", names().last())
        assertEquals("osobno dla typu", RowOrder.USED, Settings(context).rowMode(Kind.LIVE)); assertEquals(RowOrder.OWN, Settings(context).rowMode(Query.ANY))
    }

    @Test fun hiddenRowsShowOnlyWhileArranging() {
        import("Zulu/Kanal 1", "Alfa/Kanal 3", "Kino A/Film Dwa (2002)")
        db.setHidden(db.categoryIds(Kind.LIVE, "Alfa"), true); settings.setRowOff(Query.ANY, "today", true)
        assertFalse("Alfa" in names()); assertFalse(Home.entries(db, settings, q()).any { it.key == "today" })
        val all = Home.entries(db, settings, q(), hidden = true)
        assertEquals(setOf("Alfa", "Na dziś"), all.filter { it.hidden }.map { it.name }.toSet())
        assertEquals("inny typ bez zmian", 1, Home.entries(db, settings, q(Kind.MOVIE)).count { it.key == "today" })
        val now = listOf("recent", "fav", "a", "b", "c")
        assertEquals("inny rząd niżej", listOf("a"), RowOrder.pins(listOf("recent", "fav", "a", "c", "b"), listOf("a"))); assertEquals("zniknęła z listy", listOf("a", "x"), RowOrder.pins(now, listOf("a", "x")))
        assertEquals("sam przypięty zszedł", emptyList<String>(), RowOrder.pins(listOf("recent", "fav", "b", "a", "c"), listOf("a"))); assertEquals("nad stałe", emptyList<String>(), RowOrder.pins(listOf("a", "recent", "fav", "b"), listOf("a")))
        settings.setRowPins(Query.ANY, listOf("1:Kino A")); assertEquals("Kino A", names()[0])
        settings.resetRows(Query.ANY); assertEquals(emptyList<String>(), settings.rowPins(Query.ANY)); assertNull(settings.rowOwn(Query.ANY))
        assertTrue(Home.entries(db, settings, q()).any { it.key == "today" })
    }
}
