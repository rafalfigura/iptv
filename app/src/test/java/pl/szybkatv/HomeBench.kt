package pl.szybkatv

import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import pl.szybkatv.core.Kind
import pl.szybkatv.data.*
import java.io.File

/** Measures a change of the type on the home screen with 150 thousand made up items in 900 categories. Run by hand: BENCH=1. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class)
class HomeBench {
    @Test fun types() {
        assumeTrue(System.getenv("BENCH") != null)
        val app = RuntimeEnvironment.getApplication() as App; val db = app.db; val s = app.settings
        File(Source.dir(app).apply { mkdirs() }, "t.m3u").bufferedWriter().use { w ->
            w.write("#EXTM3U\n")
            repeat(150_000) { n ->
                val g = n % 300
                // Every third title comes back in another category as a version of the same thing.
                val title = if (n % 3 == 0) n % 30_000 else n
                w.write(when (n / 300 % 3) {
                    0 -> "#EXTINF:-1 group-title=\"TV $g\",Kanal $title\nhttp://h/$n.ts\n"
                    1 -> "#EXTINF:-1 group-title=\"Filmy $g\",Film $title (2020)\nhttp://h/movie/$n.mp4\n"
                    else -> "#EXTINF:-1 group-title=\"Seriale $g\",Serial $title S01E01\nhttp://h/series/$n.mp4\n"
                })
            }
        }
        val id = db.addSource("t", false, "file:t.m3u", "", "", "")
        Importer(app, db, { _, _ -> true }) {}.run(db.source(id)!!)
        val q = Home.query(s)
        fun ms(block: () -> Unit): Double { val t = System.nanoTime(); block(); return (System.nanoTime() - t) / 1e6 }
        for (k in listOf(Kind.LIVE, Kind.MOVIE, Kind.SERIES)) Home.load(db, app.guide, s, q.with(k))
        fun median(k: Int, before: () -> Unit) = List(9) { before(); ms { Home.load(db, app.guide, s, q.with(k)) } }.sorted()[4]
        for ((k, name) in listOf(Query.ANY to "wszystko", Kind.LIVE to "TV", Kind.MOVIE to "filmy", Kind.SERIES to "seriale")) {
            val cold = median(k) { db.regrouped(); db.groups() }
            Home.warm(db, s, q)
            println("BENCH $name: %d rzędów, liczone od nowa %.1f ms, policzone wcześniej %.1f ms".format(Home.entries(db, s, q.with(k)).size, cold, median(k) {}))
        }
    }
}
