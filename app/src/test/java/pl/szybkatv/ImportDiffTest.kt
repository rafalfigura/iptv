package pl.szybkatv

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import pl.szybkatv.core.Kind
import pl.szybkatv.data.*
import java.io.File
import java.util.Random

/** A refresh writes only the differences, and the result is the same as if the whole playlist were loaded anew. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ImportDiffTest {
    private val context: Context = RuntimeEnvironment.getApplication()
    private val db = Db(context)
    private val lists = File(Source.dir(context).apply { mkdirs() }, "")

    private class Line(val group: String, val name: String, val url: String, val logo: String = "")
    private fun write(file: String, all: List<Line>) = File(lists, file).writeText("#EXTM3U\n" + all.joinToString("") { "#EXTINF:-1 tvg-logo=\"${it.logo}\" group-title=\"${it.group}\",${it.name}\n${it.url}\n" })
    private fun account(file: String, d: Db = db) = d.addSource(file, false, "file:$file", "", "", "")
    private fun load(id: Long, d: Db = db, said: (String) -> Unit = {}) = Importer(context, d, { _, _ -> true }, said).run(d.source(id)!!)
    private fun Db.rows(sql: String) = readableDatabase.rawQuery(sql, null).use { c -> List(c.count) { c.moveToNext(); (0 until c.columnCount).joinToString("|") { c.getString(it) ?: "NULL" } } }

    /** Everything that can be seen, without numbers and without the time of adding; equally good versions from many accounts stand in the order of loading, so ranks are left out. */
    private fun Db.picture(id: Long): List<String> =
        rows("SELECT kind,raw,name,adult,hidden FROM category WHERE source=$id ORDER BY id") +
        rows("SELECT i.kind,i.name,i.norm,i.region,i.quality,i.year,i.rating,i.logo,i.url,i.key,i.alt,i.raw,c.raw,f.norm FROM item i LEFT JOIN category c ON c.id=i.cat AND c.source=i.source LEFT JOIN fts f ON f.docid=i.id WHERE i.source=$id ORDER BY i.id") +
        rows("SELECT i.key,e.season,e.number,e.title,e.url,e.key FROM episode e LEFT JOIN item i ON i.id=e.show WHERE e.source=$id ORDER BY i.key,e.season,e.number,e.key") +
        rows("SELECT i.key,v.grp FROM version v LEFT JOIN item i ON i.id=v.item ORDER BY v.grp,i.key").filter { it.startsWith("$id:") || it.startsWith("NULL") }
    private fun Db.sound() {
        assertEquals(rows("SELECT COUNT(*) FROM item"), rows("SELECT COUNT(*) FROM fts"))
        assertEquals(listOf("0"), rows("SELECT COUNT(*) FROM version WHERE item NOT IN (SELECT id FROM item) OR n NOT IN (SELECT id FROM item)"))
        assertEquals(listOf("0"), rows("SELECT COUNT(*) FROM item WHERE id<=0 OR cat NOT IN (SELECT id FROM category)"))
    }

    @Test fun sameAsLoadingAnew() {
        val r = Random(11)
        fun line(n: Int) = when (n % 4) {
            0 -> Line("TV ${n % 3}", "Kanał ${n % 9} HD", "http://h/$n.ts")
            1 -> Line("Kino ${n % 5}", "Film ${n % 30} (${2000 + n % 2})", "http://h/movie/$n.mp4", "http://i/$n.png")
            2 -> Line("Seriale", "Serial ${n % 7} S01E${10 + n % 40}", "http://h/series/$n.mkv")
            else -> Line("Kino ${n % 5}", "Król $n (2010)", "http://h/movie/$n.mp4")
        }
        val now = (1..160).map(::line).toMutableList(); var next = 1000
        // Other accounts before and after, so that numbers have limits on both sides.
        write("a.m3u", (5000..5020).map(::line)); write("c.m3u", (6000..6020).map(::line)); write("b.m3u", now)
        val a = account("a.m3u"); val b = account("b.m3u"); val c = account("c.m3u")
        for (id in listOf(a, b, c)) load(id)
        var few = 0
        repeat(25) { round ->
            repeat(1 + r.nextInt(6)) {
                val at = r.nextInt(now.size)
                when (r.nextInt(7)) {
                    0 -> now.removeAt(at)
                    1 -> now.add(at, line(next++))
                    2 -> now.add(0, line(next++))
                    3 -> now.add(r.nextInt(now.size), now.removeAt(at))
                    4 -> now[at] = now[at].run { Line(group, "$name Nowa", url, logo) }
                    5 -> now[at] = now[at].run { Line("Grupa $round", name, url, "http://i/x$round.png") }
                    else -> now.add(now[at]) // the same address twice
                }
            }
            if (round == 12) now.shuffle(r)
            val before = db.rows("SELECT id FROM item WHERE source=$b").toSet()
            write("b.m3u", now); load(b)
            if (db.rows("SELECT id FROM item WHERE source=$b").count { it in before } > now.size / 2) few++
            context.deleteDatabase("anew.db")
            val fresh = Db(object : android.content.ContextWrapper(context) { override fun getDatabasePath(n: String) = super.getDatabasePath("anew.db"); override fun openOrCreateDatabase(n: String, m: Int, f: android.database.sqlite.SQLiteDatabase.CursorFactory?, e: android.database.DatabaseErrorHandler?) = super.openOrCreateDatabase("anew.db", m, f, e) })
            for (f in listOf("a.m3u", "b.m3u", "c.m3u")) { val id = account(f, fresh); Importer.notes(context, id).let { n -> val kept = n.takeIf { it.exists() }?.readBytes(); n.delete(); load(id, fresh); if (kept != null) n.writeBytes(kept) } }
            for (id in listOf(a, b, c)) assertEquals("runda $round, konto $id", fresh.picture(id).joinToString("\n"), db.picture(id).joinToString("\n"))
            db.sound(); fresh.close()
        }
        assertTrue("zwykle prawie wszystko zostaje na miejscu: $few", few > 18)
    }

    @Test fun nothingNewWritesNothing() {
        write("a.m3u", (1..50).map { Line("Kino", "Film $it (2001)", "http://h/movie/$it.mp4") }); val a = account("a.m3u")
        assertTrue(load(a)); val at = db.source(a)!!.updated
        assertFalse(load(a)); assertNotEquals("czas odświeżenia i tak się zmienia", at, db.source(a)!!.updated)
        // Without notes, as right after an update of the app.
        Importer.notes(context, a).delete(); val ids = db.rows("SELECT id FROM item"); assertFalse(load(a)); assertEquals(ids, db.rows("SELECT id FROM item"))
        // Notes that do not belong to what is in the database are not trusted.
        db.writableDatabase.execSQL("UPDATE item SET name='Zepsuty' WHERE name='Film 7'"); db.writableDatabase.execSQL("UPDATE source SET updated=5")
        assertTrue(load(a)); assertEquals(listOf("0"), db.rows("SELECT COUNT(*) FROM item WHERE name='Zepsuty'"))
    }

    /** What the viewer adds during a refresh is stored at once and shows up at once. */
    @Test(timeout = 60_000) fun addingToWatchDoesNotWaitForTheList() {
        val all = (1..30_000).map { Line("Kino", "Film $it (2001)", "http://h/movie/$it.mp4") }
        write("a.m3u", all); val a = account("a.m3u"); load(a)
        val watch = Query(Query.ANY, Query.WATCH, emptySet(), 0, 0, false)
        write("a.m3u", all + Line("Kino", "Nowy (2002)", "http://h/movie/n.mp4"))
        var added = false
        load(a) { if (!added && it.startsWith("Sprawdzam")) { added = true
            val t = Thread { db.setWatch("$a:http://h/movie/5.mp4", true) }.apply { start() }; t.join(10_000)
            assertEquals(listOf("Film 5"), db.itemsInOrder(db.ids(watch).toList()).map { i -> i.name }) } }
        assertTrue(added); assertEquals(1, db.ids(watch).size); assertEquals(30_001, db.ids(Query(Query.ANY, Query.ALL, emptySet(), 0, 0, false)).size)
    }

    @Test fun accountDeletedOnTheWayStaysDeleted() {
        write("a.m3u", (1..6000).map { Line("Kino", "Film $it (2001)", "http://h/movie/$it.mp4") }); val a = account("a.m3u")
        assertFalse(load(a) { if (it.startsWith("Sprawdzam")) db.deleteSource(a) })
        assertEquals(listOf("0"), db.rows("SELECT COUNT(*) FROM item"))
    }

    @Test fun categoryHiddenOnTheWayStaysHidden() {
        val all = (1..6000).map { Line(if (it % 2 == 0) "Kino" else "Bajki", "Film $it (2001)", "http://h/movie/$it.mp4") }
        write("a.m3u", all); val a = account("a.m3u"); load(a); write("a.m3u", listOf(Line("Nowa", "Pierwszy (2003)", "http://h/movie/p.mp4")) + all)
        load(a) { if (it.startsWith("Sprawdzam")) db.setHidden(db.categoryIds(Kind.MOVIE, "Bajki"), true) }
        assertEquals(listOf("Nowa|0", "Bajki|1", "Kino|0"), db.rows("SELECT raw,hidden FROM category ORDER BY id"))
    }
}
