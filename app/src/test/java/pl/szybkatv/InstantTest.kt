package pl.szybkatv

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import pl.szybkatv.core.Kind
import pl.szybkatv.data.*
import pl.szybkatv.ui.*
import java.io.File
import java.time.Duration
import java.util.concurrent.CountDownLatch

/** A change of the type shows a screen that is already in memory, and nobody waits for the database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "pl-w960dp-h540dp-land-xhdpi")
class InstantTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private lateinit var a: MainActivity
    private val rows get() = views(a.window.decorView).filterIsInstance<RowsView>().single()
    @Suppress("UNCHECKED_CAST") private val list get() = field(rows, "rows") as List<Row>
    private val names get() = list.map { it.name }

    @Before fun start() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        Net.halted = true
        Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, Vpn.State.CONFIRMED)
        app.settings.guideUrl = ""; app.settings.type = Query.ANY
        fun group(name: String, path: String, title: String, end: String) = (1..9).joinToString("") { "#EXTINF:-1 group-title=\"$name\",${title.replace("#", "$it")}\nhttp://h/$path${name.hashCode()}$it.$end\n" }
        File(Source.dir(app).apply { mkdirs() }, "t.m3u").writeText("#EXTM3U\n" + (1..9).joinToString("") { group("Kanały $it", "", "Stacja $it #", "ts") + group("Kino $it", "movie/", "Film $it # (2021)", "mp4") + group("Seria $it", "series/", "Opowieść $it # S01E01", "mp4") })
        val s = app.db.addSource("t", false, "file:t.m3u", "", "", "")
        Importer(app, app.db, { _, _ -> true }) {}.run(app.db.source(s)!!)
        a = Robolectric.buildActivity(MainActivity::class.java).setup().get(); settle(60)
    }

    private fun field(o: Any, name: String): Any? = o.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(o)
    private fun settle(n: Int = 40) = repeat(n) { Thread.sleep(10); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30)) }
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun choose(name: String) = views(views(a.window.decorView).filterIsInstance<TopBar>().single()).single { it.contentDescription == name }.performClick()
    private fun ready(k: Int) = app.shelf.get(Home.query(app.settings).with(k), app.dataVersion)

    /** Runs [block] while every read for the screen is stopped. */
    private fun withoutDatabase(block: () -> Unit) { val gate = CountDownLatch(1); app.read { gate.await() }; try { block() } finally { gate.countDown() } }

    @Test fun everyTypeIsShownWithoutTheDatabase() {
        for (k in listOf(Query.ANY, Kind.LIVE, Kind.MOVIE, Kind.SERIES)) assertNotNull("$k", ready(k))
        withoutDatabase {
            for ((name, first) in listOf("Filmy" to "Kino 1", "Seriale" to "Seria 1", "TV" to "Kanały 1", "Wszystko" to "Kanały 1")) {
                choose(name); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40))
                assertTrue("$name: $names", first in names)
                val tiles = views(rows).filterIsInstance<Tile>()
                val seen = tiles.filter { val at = IntArray(2); it.getLocationInWindow(at); at[1] < 1080 }
                assertTrue(seen.isNotEmpty()); assertTrue("$name: empty tiles", seen.all { field(it, "item") != null })
            }
        }
        settle(); assertEquals(Query.ANY, app.settings.type); assertTrue("Kanały 1" in names)
    }

    /** The check behind a screen from memory changes nothing when nothing is new, and corrects it when something is. */
    @Test fun screenFromMemoryIsCheckedInTheBackground() {
        choose("Filmy"); val shown = list; settle(); assertSame("no second layout", shown, list)
        choose("Seriale"); settle()
        val film = app.db.itemsInOrder(app.db.ids(Home.query(app.settings).with(Kind.MOVIE), 1).toList()).single()
        app.db.setFavourite(film.key, true) // without telling the screens
        choose("Filmy"); assertFalse(list.any { it.id == "fav" }); settle(); assertTrue("$names", list.any { it.id == "fav" })
    }

    @Test fun hiddenCategoryNeverComesBackFromMemory() {
        assertTrue(ready(Kind.MOVIE)!!.home.rows.any { it.name == "Kino 1" })
        app.db.setHidden(app.db.categoryIds(Kind.MOVIE, "Kino 1"), true); app.changed()
        assertNull(ready(Kind.MOVIE))
        choose("Filmy"); settle(60); assertFalse("$names", "Kino 1" in names); assertTrue("Kino 2" in names)
        assertFalse(ready(Query.ANY)!!.home.rows.any { it.name == "Kino 1" })
    }

    /** Rows are used again and do not pile up with every change. */
    @Test fun changesDoNotLeaveRowsBehind() {
        fun round() { for (n in listOf("Filmy", "Seriale", "TV", "Wszystko")) { choose(n); settle(5) } }
        repeat(2) { round() }; val before = (field(rows, "holders") as List<*>).size
        repeat(5) { round() }; assertEquals(before, (field(rows, "holders") as List<*>).size)
    }

    @Test fun exactResultsDoNotNeedTheDictionary() {
        val f = Finder(app.db); val q = Home.query(app.settings)
        assertFalse(f.ready); assertTrue(f.find("opowiesc 1", q).isNotEmpty()); assertTrue(f.find("opwoiesc", q).isEmpty())
        f.prepare(); assertTrue(f.ready); assertTrue(f.find("opwoiesc", q, typos = false).isEmpty()); assertTrue(f.find("opwoiesc", q).isNotEmpty())
        app.db.setFavourite("x", true); app.changed(); assertTrue("favourites change no words", f.ready)
        app.db.regrouped(); assertFalse(f.ready)
    }

    @Test fun drawFindsWhatIsLeft() {
        val db = app.db; val q = Home.query(app.settings); val all = db.ids(q.with(Kind.MOVIE))
        assertEquals(81, all.size); repeat(20) { assertTrue(db.draw(Kind.MOVIE, q, null).all { it in all }) }
        for (i in db.itemsInOrder(all.drop(1).toList())) db.markPlayed(i.key)
        repeat(5) { assertArrayEquals("the last unwatched one is found in any category", longArrayOf(all[0]), db.draw(Kind.MOVIE, q, null)) }
        assertEquals(0, db.draw(Kind.MOVIE, q, all[0]).size)
    }
}
