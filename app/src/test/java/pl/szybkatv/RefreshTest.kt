package pl.szybkatv

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Refresh
import pl.szybkatv.data.*
import java.io.File

class RefreshTest {
    private val h = 3600_000L; private val m = 60_000L; private val now = 1_000 * h

    @Test fun schedule() {
        assertFalse(Refresh.due(now - 23 * h, 0, 0, 24, now)); assertTrue(Refresh.due(now - 24 * h, 0, 0, 24, now))
        assertTrue(Refresh.due(now - 7 * h, 0, 0, 6, now)); assertFalse(Refresh.due(now - 900 * h, 0, 0, 0, now))
        assertTrue(Refresh.due(0, 0, 0, 0, now)); assertTrue(Refresh.due(now + 50 * h, 0, 0, 24, now))
    }

    @Test fun retries() {
        for ((fails, wait) in listOf(1 to 15 * m, 2 to h, 3 to 4 * h, 9 to 4 * h)) {
            assertFalse(Refresh.due(0, now - wait + m, fails, 24, now)); assertTrue(Refresh.due(0, now - wait, fails, 24, now))
        }
    }

    @Test fun suspiciousList() {
        fun v(old: Int, new: Int, manual: Boolean = false, held: Int = 0, at: Long = 0) = Refresh.verdict(old, new, manual, held, at, now) == Refresh.Verdict.TAKE
        assertTrue(v(0, 10)); assertTrue(v(100, 50)); assertFalse(v(100, 49)); assertTrue(v(100, 3, manual = true))
        assertTrue(v(100, 40, held = 42, at = now - h)); assertFalse(v(100, 40, held = 42, at = now - 20 * m)); assertFalse(v(100, 10, held = 42, at = now - h))
    }
}

/** A real SQLite database: what survives a playlist refresh. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ImportTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db = Db(context)
    private val file = File(Source.dir(context).apply { mkdirs() }, "t.m3u")
    private val id = db.addSource("t", false, "file:t.m3u", "", "", "")
    private val all = Query(Query.ANY, Query.ALL, emptySet(), 0, 0, false)

    private fun list(vararg n: String) = file.writeText("#EXTM3U\n" + n.joinToString("") { "#EXTINF:-1 group-title=\"${if (it.startsWith("Film")) "Filmy" else "Polska"}\",$it\nhttp://h/${if (it.startsWith("Film")) "movie/" else ""}${it.replace(' ', '_')}.${if (it.startsWith("Film")) "mp4" else "ts"}\n" })
    private fun import(accept: (Int, Int) -> Boolean = { _, _ -> true }) = Importer(context, db, accept) {}.run(db.source(id)!!)
    private fun names() = db.items(db.ids(all).toList()).map { it.name }.toSet()
    private fun item(name: String) = db.items(db.ids(all).toList()).first { it.name == name }

    @Test fun twoImportsKeepUserState() {
        list("Kanal A", "Kanal B", "Film Jeden (2001)", "Film Dwa (2002)"); import()
        assertEquals(4, names().size)
        val film = item("Film Jeden"); val tv = item("Kanal A")
        db.setFavourite(tv.key, true); db.markPlayed(film.key); db.saveProgress(film.key, 60_000, 600_000)
        val cat = db.categories(all).first { it.kind == Kind.LIVE }; db.hideCategory(cat.id)
        assertEquals(0, db.addedIds(all, 30, 10).size)

        import()
        assertEquals(60_000, item("Film Jeden").pos); assertEquals(1, db.hiddenCount())
        assertEquals(setOf("Film Jeden", "Film Dwa"), names()); assertEquals(0, db.addedIds(all, 30, 10).size)

        list("Kanal A", "Kanal B", "Film Jeden (2001)", "Film Trzy (2003)"); import()
        assertEquals(setOf("Film Jeden", "Film Trzy"), names()); assertEquals(60_000, item("Film Jeden").pos)
        assertEquals(listOf("Film Trzy"), db.itemsInOrder(db.addedIds(all, 30, 10).toList()).map { it.name })
        db.unhideAll(); assertTrue(item("Kanal A").fav)
        assertEquals(listOf("Film Jeden"), db.itemsInOrder(db.ids(Query(Query.ANY, Query.RECENT, emptySet(), 0, 0, false)).toList()).map { it.name })
    }

    @Test fun forgettingRemovesHistoryAndProgressOnly() {
        list("Film Jeden (2001)", "Film Dwa (2002)"); import()
        val a = item("Film Jeden"); val b = item("Film Dwa")
        for (i in listOf(a, b)) { db.markPlayed(i.key); db.saveProgress(i.key, 60_000, 600_000) }
        db.setFavourite(a.key, true)
        db.forgetPlayed(listOf(a.key))
        val recent = Query(Query.ANY, Query.RECENT, emptySet(), 0, 0, false)
        assertEquals(listOf("Film Dwa"), db.itemsInOrder(db.ids(recent).toList()).map { it.name })
        assertEquals(0, item("Film Jeden").pos); assertTrue(item("Film Jeden").fav); assertEquals(60_000, item("Film Dwa").pos)
    }

    @Test fun favouritesSurviveImportNewestFirst() {
        fun fav(kind: Int = Query.ANY) = db.itemsInOrder(db.ids(Query(kind, Query.FAVOURITES, emptySet(), 0, 0, false)).toList()).map { it.name }
        list("Kanal A", "Kanal B", "Film Jeden (2001)"); import()
        db.writableDatabase.execSQL("INSERT INTO state(key,fav) VALUES(?,1)", arrayOf(item("Kanal B").key)) // a record from an older version
        for (n in listOf("Kanal A", "Film Jeden")) { db.setFavourite(item(n).key, true); Thread.sleep(3) }
        assertEquals(listOf("Film Jeden", "Kanal A", "Kanal B"), fav())
        list("Kanal B", "Film Dwa (2002)", "Film Jeden (2001)", "Kanal A"); import()
        assertEquals(listOf("Film Jeden", "Kanal A", "Kanal B"), fav()); assertEquals(listOf("Film Jeden"), fav(Kind.MOVIE)); assertTrue(item("Kanal B").fav)
        db.setFavourite(item("Film Jeden").key, false)
        assertEquals(listOf("Kanal A", "Kanal B"), fav()); assertEquals(2, db.favourites())
    }

    @Test fun badListLeavesTheOldOne() {
        list("Kanal A", "Kanal B", "Kanal C"); import(); val before = names(); val at = db.source(id)!!.updated
        file.writeText("<html>błąd</html>"); assertThrows(java.io.IOException::class.java) { import() }
        file.writeText("#EXTM3U\n"); assertThrows(java.io.IOException::class.java) { import() }
        list("Kanal A"); var seen = 0 to 0
        assertThrows(Importer.Suspicious::class.java) { import { o, n -> seen = o to n; false } }
        assertEquals(3 to 1, seen); assertEquals(before, names()); assertEquals(at, db.source(id)!!.updated)
    }

    /** Deleting a test playlist: favourites and progress move to the same thing on the other playlist, and nothing is left of the rest. */
    @Test fun deletingListMovesStateAndLeavesNoOrphans() {
        list("Kanal A", "Kanal B", "Film Jeden (2001)", "Film Dwa (2002)"); import()
        val second = db.addSource("u", false, "file:u.m3u", "", "", "")
        File(Source.dir(context), "u.m3u").writeText("#EXTM3U\n#EXTINF:-1 group-title=\"Inne\",Kanal A\nhttp://k/a.ts\n#EXTINF:-1 group-title=\"Kino\",Film Jeden (2001)\nhttp://k/movie/j.mp4\n")
        Importer(context, db) {}.run(db.source(second)!!)
        fun key(name: String, source: Long) = db.readableDatabase.rawQuery("SELECT key FROM item WHERE name=? AND source=$source", arrayOf(name)).use { it.moveToFirst(); it.getString(0) }
        fun count(sql: String) = db.readableDatabase.rawQuery("SELECT COUNT(*) FROM $sql", null).use { it.moveToFirst(); it.getInt(0) }
        for (n in listOf("Kanal A", "Kanal B")) db.setFavourite(key(n, id), true)
        for (n in listOf("Film Jeden", "Film Dwa")) { db.markPlayed(key(n, id)); db.saveProgress(key(n, id), 60_000, 600_000) }
        assertEquals(mapOf("Kanal A" to key("Kanal A", second), "Kanal B" to null), db.favouritesOf(id).toMap())

        db.deleteSource(id)
        assertTrue(item("Kanal A").fav); assertEquals(60_000, item("Film Jeden").pos); assertEquals(1, db.favourites())
        assertEquals(listOf("Film Jeden"), db.itemsInOrder(db.ids(Query(Query.ANY, Query.RECENT, emptySet(), 0, 0, false)).toList()).map { it.name })
        assertEquals(listOf(second), db.sources().map { it.id })
        for (t in listOf("state", "showlast", "meta", "choice", "guide")) assertEquals(t, 0, count("$t WHERE key NOT LIKE '$second:%'"))
        for (t in listOf("item", "category", "episode", "firstseen", "guideurl", "hidden")) assertEquals(t, 0, count("$t WHERE source<>$second"))
        assertEquals(0, count("usage")); assertEquals(2, count("item")); assertEquals(count("item"), count("fts"))
    }
}
