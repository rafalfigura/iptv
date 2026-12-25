package pl.szybkatv

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import pl.szybkatv.core.Kind
import pl.szybkatv.data.*
import java.io.File

/** "To watch": adding, the row's place, a playlist refresh and disappearing after watching. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class WatchTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db = Db(context)
    private val settings = Settings(context)
    private val id = db.addSource("t", false, "file:w.m3u", "", "", "")
    private fun q(kind: Int = Query.ANY, cat: Long = Query.ALL) = Query(kind, cat, emptySet(), 0, 0, false)
    private fun load() {
        File(Source.dir(context).apply { mkdirs() }, "w.m3u").writeText("#EXTM3U\n" + listOf("Film Jeden (2001)", "Film Dwa (2002)", "Film Trzy (2003)").joinToString("") {
            "#EXTINF:-1 group-title=\"Filmy\",$it\nhttp://h/movie/${it.replace(' ', '_')}.mp4\n" } + "#EXTINF:-1 group-title=\"Polska\",Kanal\nhttp://h/k.ts\n")
        Importer(context, db) {}.run(db.source(id)!!)
    }
    private fun film(n: String) = db.items(db.ids(q(Kind.MOVIE)).toList()).first { it.name == n }
    private fun list(kind: Int = Query.ANY) = db.itemsInOrder(db.ids(q(kind, Query.WATCH)).toList()).map { it.name }
    private fun rows(kind: Int = Query.ANY) = Home.entries(db, settings, q(kind)).filter { it.category == null }.map { it.key }
    private fun add(n: String) { db.setWatch(film(n).key, true); Thread.sleep(3) }

    @Test fun newestFirstAndPlaceOfTheRow() {
        load(); assertTrue(list().isEmpty())
        add("Film Jeden"); assertEquals(listOf("recent", "fav", "watch", "today", "added"), rows())
        add("Film Trzy"); assertEquals(listOf("watch", "recent", "fav", "today", "added"), rows())
        assertEquals(listOf("Film Trzy", "Film Jeden"), list()); assertEquals(2, Home.entries(db, settings, q())[0].count)
        // Counts in the selected type.
        assertEquals(listOf("recent", "fav", "watch", "today", "added"), rows(Kind.SERIES)); assertFalse("watch" in rows(Kind.LIVE))
        load(); assertEquals("odświeżenie listy", listOf("Film Trzy", "Film Jeden"), list())
        assertFalse("osobno od ulubionych", film("Film Jeden").fav); assertTrue(film("Film Jeden").watch)
        db.setWatch(film("Film Trzy").key, false); assertEquals(listOf("Film Jeden"), list())
    }

    @Test fun filmGoesAwayOnlyWhenFinished() {
        load(); add("Film Jeden"); val k = film("Film Jeden").key
        db.markPlayed(k); assertNull(db.saveProgress(k, 500, 1000)); assertEquals(1, list().size)
        assertEquals(true, db.saveProgress(k, 960, 1000)); assertTrue(db.dropWatched(k)); assertTrue(list().isEmpty())
        assertFalse("drugi raz nie ma czego zdejmować", db.dropWatched(k)); assertEquals(false, db.saveProgress(k, 960, 1000))
    }

    /** The same as the player does: writes on the way, and removal from the list after leaving. */
    @Test fun placeAtExitDecides() {
        load(); val k = film("Film Jeden").key
        fun watch(vararg percent: Int): Boolean {
            db.setWatch(k, true); val s = pl.szybkatv.core.Session<String>()
            for (p in percent) s.note(k, db.saveProgress(k, p * 10L, 1000, undo = s.fresh(k)))
            return s.take().any { (key, first) -> db.dropWatched(key, first = first) }
        }
        assertFalse(watch(50, 89)); assertFalse("cofnięty po przekroczeniu progu", watch(50, 92, 40))
        assertEquals("miejsce do wznowienia, bez oznaczenia", Triple(400L, 1000L, false), db.state(k))
        assertTrue(watch(90)); assertTrue(watch(50, 95, 100)); assertTrue(watch(92, 40, 91))
        assertFalse(watch(95, 40)); assertTrue("wcześniejsze obejrzenie zostaje", db.state(k).third)
    }

    @Test fun seriesGoesAwayAfterAllEpisodes() {
        load(); add("Film Dwa"); val show = film("Film Dwa").key; val e = listOf("$show/1", "$show/2")
        db.saveProgress(e[0], 990, 1000); assertFalse(db.dropWatched(show, e[0], e)); assertFalse(db.dropWatched(show, e[0], emptyList()))
        db.saveProgress(e[1], 990, 1000); assertTrue(db.dropWatched(show, e[1], e)); assertTrue(list().isEmpty())
        // An already watched series added again disappears only after its last episode.
        add("Film Dwa"); assertFalse(db.dropWatched(show, e[0], e, first = false)); assertTrue(db.dropWatched(show, e[1], e, first = false))
    }
}
