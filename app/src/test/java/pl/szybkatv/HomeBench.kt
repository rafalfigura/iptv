package pl.szybkatv

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import pl.szybkatv.core.Kind
import pl.szybkatv.data.*
import pl.szybkatv.ui.*
import java.io.File
import java.time.Duration
import java.util.Random

/** Measures the home screen and searching with 250 thousand made up films, 30 thousand channels and 40 thousand series. Run by hand: BENCH=1. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "pl-w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class HomeBench {
    private val app = RuntimeEnvironment.getApplication() as App
    private val names = listOf("wszystko" to Query.ANY, "TV" to Kind.LIVE, "filmy" to Kind.MOVIE, "seriale" to Kind.SERIES)
    private fun ms(block: () -> Unit): Double { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1e6 }
    private fun List<Double>.middle() = sorted()[size / 2]
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun say(text: String) = println("BENCH $text")

    private fun playlist() {
        val r = Random(5)
        val syl = "ka mo ra ti ne lo sza prze wie dom kot noc las mia sto bra ter sin del far gor hal pol ska tel wiz ja na da ru chi pla net dra gon".split(' ')
        val vocab = List(40_000) { (0..1 + r.nextInt(3)).joinToString("") { syl[r.nextInt(syl.size)] } }
        fun title() = (0..1 + r.nextInt(3)).joinToString(" ") { vocab[(Math.pow(r.nextDouble(), 3.0) * vocab.size).toInt()] }
        val films = ArrayList<String>()
        File(Source.dir(app).apply { mkdirs() }, "t.m3u").bufferedWriter().use { w ->
            w.write("#EXTM3U\n")
            repeat(30_000) { n -> w.write("#EXTINF:-1 tvg-logo=\"http://h/logo/$n.png\" group-title=\"TV ${n % 300}\",${if (n == 777) "Eska Rock TV" else title() + " $n"}\nhttp://h/$n.ts\n") }
            repeat(250_000) { n ->
                // Every third title comes back in another category as a version of the same thing.
                val t = if (n % 3 == 0 && films.size > 1000) films[r.nextInt(films.size)] else title() + " (${1960 + r.nextInt(66)})"
                films += t
                w.write("#EXTINF:-1 tvg-logo=\"http://h/poster/$n.jpg\" group-title=\"Filmy ${n % 500}\",$t\nhttp://h/movie/$n.mp4\n")
            }
            repeat(40_000) { n -> w.write("#EXTINF:-1 tvg-logo=\"http://h/series/$n.jpg\" group-title=\"Seriale ${n % 250}\",${title()} $n S01E01\nhttp://h/series/$n.mp4\n") }
        }
        val id = app.db.addSource("t", false, "file:t.m3u", "", "", "")
        say("import %.0f ms".format(ms { Importer(app, app.db, { _, _ -> true }) {}.run(app.db.source(id)!!) }))
        val db = app.db
        for (k in 0..2) for (i in db.itemsInOrder(db.ids(Query(k, Query.ALL, emptySet(), 0, 0, false), 40).toList())) { db.markPlayed(i.key); db.setFavourite(i.key, true); if (k > 0) db.setWatch(i.key, true) }
    }

    /** Which way SQLite takes to the history and how long it takes. */
    private fun explain(kind: String) = listOf("", "+").forEach { plus ->
        val w = plus + if (kind == "ANY") "i.kind IN (0,1,2)" else "i.kind=$kind"
        val sql = "SELECT i.id FROM state s CROSS JOIN item i ON i.key=s.key WHERE s.played>0 AND $w AND i.cat NOT IN (SELECT id FROM category WHERE adult=1) GROUP BY i.key ORDER BY s.played DESC LIMIT 60"
        val plan = app.db.readableDatabase.rawQuery("EXPLAIN QUERY PLAN $sql", null).use { c -> List(c.count) { c.moveToNext(); c.getString(3) } }
        say("historia $w: %.1f ms, $plan".format(ms { app.db.readableDatabase.rawQuery(sql, null).use { it.count } }))
    }

    @Test fun screen() {
        assumeTrue(System.getenv("BENCH") != null)
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        Net.halted = true
        Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, Vpn.State.CONFIRMED)
        app.settings.guideUrl = ""; app.settings.type = Query.ANY
        playlist()
        val main = shadowOf(Looper.getMainLooper())
        val item = Tile::class.java.getDeclaredField("item").apply { isAccessible = true }
        lateinit var a: MainActivity
        val rows by lazy { views(a.window.decorView).filterIsInstance<RowsView>().single() }
        val list = RowsView::class.java.getDeclaredField("rows").apply { isAccessible = true }
        /** Main thread time until every tile on screen has its content, and the whole time. */
        fun wait(old: Any?): Pair<Double, Double> {
            var busy = 0.0
            val all = ms {
                val end = System.nanoTime() + 6_000_000_000
                while (System.nanoTime() < end) {
                    busy += ms { main.idleFor(Duration.ofMillis(16)) }
                    val seen = views(rows).filterIsInstance<Tile>().filter { t -> val r = IntArray(2); t.getLocationInWindow(r); r[1] < 1080 && r[0] < 1920 }
                    if (list.get(rows) !== old && !rows.isLayoutRequested && seen.isNotEmpty() && seen.all { item.get(it) != null }) break
                    Thread.sleep(1)
                }
                if (System.nanoTime() >= end) say("NIEPEŁNE: " + views(rows).filterIsInstance<Tile>().filter { item.get(it) == null }.map { (it.tag as? Row)?.let { r -> "${r.name}/${r.items?.size}/${r.shown}" } }.distinct().take(5) + ", kafelków ${views(rows).filterIsInstance<Tile>().size}, rzędów ${(list.get(rows) as List<*>).size}, layout ${rows.isLayoutRequested}, nowe ${list.get(rows) !== old}")
            }
            return busy to all
        }
        app.db.regrouped()
        val start = ms { a = Robolectric.buildActivity(MainActivity::class.java).setup().get(); wait(null) }
        say("start %.0f ms".format(start))
        fun change(name: String): Triple<Double, Double, Double> {
            val old = list.get(rows)
            val label = mapOf("wszystko" to "Wszystko", "TV" to "TV", "filmy" to "Filmy", "seriale" to "Seriale").getValue(name)
            val chip = views(views(a.window.decorView).filterIsInstance<TopBar>().single()).single { it.contentDescription == label }
            val click = ms { chip.performClick() }
            val (busy, all) = wait(old)
            return Triple(click, busy + click, all + click)
        }
        change("filmy").let { say("pierwsza zmiana na filmy zaraz po starcie: wątek ekranu %.1f ms, do pełnych kafelków %.1f ms".format(it.second, it.third)) }
        repeat(200) { main.idleFor(Duration.ofMillis(30)); Thread.sleep(20) }
        val times = HashMap<String, ArrayList<Triple<Double, Double, Double>>>()
        repeat(5) { for (n in listOf("seriale", "TV", "filmy", "wszystko")) { times.getOrPut(n) { ArrayList() } += change(n); repeat(20) { main.idleFor(Duration.ofMillis(30)); Thread.sleep(10) } } }
        for ((n, t) in times) say("zmiana na $n: klik %.1f ms, wątek ekranu %.1f ms, do pełnych kafelków %.1f ms".format(t.map { it.first }.middle(), t.map { it.second }.middle(), t.map { it.third }.middle()))

        val q = Home.query(app.settings)
        explain("ANY"); for (k in 0..2) explain("$k")
        for ((n, k) in names) { app.db.regrouped(); app.db.groups(); say("dane $n: liczone od nowa %.1f ms, potem %.1f ms".format(ms { Home.load(app.db, app.guide, app.settings, q.with(k)) }, List(3) { ms { Home.load(app.db, app.guide, app.settings, q.with(k)) } }.middle())) }
        app.settings.setDailyKey(Kind.MOVIE, "x", "x")
        say("losowanie „Na dziś” %.1f ms".format(ms { Home.today(app.db, app.settings, q, Kind.MOVIE) }))

        val finder = Finder(app.db)
        say("słownik literówek %.0f ms".format(ms { finder.prepare() }))
        for ((n, k) in names) for (text in listOf("k", "ka", "kam", "kamora", "eska rock", "kamroa", "ra ti", "zzzzqq")) {
            var hits = emptyList<Hit>()
            val t = List(7) { ms { hits = finder.find(text, q.with(k)) } }.middle()
            val first = List(7) { ms { finder.find(text, q.with(k), typos = false) } }.middle()
            say("szukanie $n %-10s %4d wyników, pierwsze %.1f ms, wszystkie %.1f ms, kafelki %.1f ms".format(text, hits.size, first, t, ms { app.db.itemsInOrder(hits.map { it.id }) }))
        }
    }
}
