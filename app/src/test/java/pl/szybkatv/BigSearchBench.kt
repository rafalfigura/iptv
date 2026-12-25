package pl.szybkatv

import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import pl.szybkatv.data.*
import java.io.File
import java.util.Random

/** Measures search on an artificial playlist of 150 thousand items. Run by hand: BENCH=1. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class BigSearchBench {
    @Test fun search() {
        assumeTrue(System.getenv("BENCH") != null)
        val context = RuntimeEnvironment.getApplication()
        val db = Db(context)
        val r = Random(5)
        val syl = "ka mo ra ti ne lo sza prze wie dom kot noc las mia sto bra ter sin del far gor hal pol ska tel wiz ja na da ru chi pla net dra gon".split(' ')
        // Common words repeat thousands of times, rare ones once, as on real playlists.
        val vocab = List(40_000) { (0..1 + r.nextInt(3)).joinToString("") { syl[r.nextInt(syl.size)] } }
        fun word() = vocab[(Math.pow(r.nextDouble(), 3.0) * vocab.size).toInt()]
        val groups = listOf("Polska", "Filmy", "Seriale", "UK", "Sport")
        File(Source.dir(context).apply { mkdirs() }, "t.m3u").bufferedWriter().use { w ->
            w.write("#EXTM3U\n")
            repeat(150_000) { n ->
                val film = n % 3 > 0
                val name = (0..r.nextInt(4)).joinToString(" ") { word() } + if (film) " (${1960 + r.nextInt(66)})" else " HD"
                w.write("#EXTINF:-1 group-title=\"${groups[r.nextInt(5)]}\",${if (n == 777) "Eska Rock TV" else name}\nhttp://h/${if (film) "movie/$n.mp4" else "$n.ts"}\n")
            }
        }
        val id = db.addSource("t", false, "file:t.m3u", "", "", "")
        var t = System.nanoTime()
        Importer(context, db, { _, _ -> true }) {}.run(db.source(id)!!)
        println("import ${(System.nanoTime() - t) / 1_000_000} ms")
        val finder = Finder(db, Guide(context, db, Settings(context)))
        t = System.nanoTime(); finder.prepare(1); println("słownik ${(System.nanoTime() - t) / 1_000_000} ms")
        val q = Query(Query.ANY, Query.ALL, setOf("PL"), 0, 0, false)
        for (text in listOf("k", "ka", "eska", "eksa", "eska rock", "kamora", "kamroa", vocab[3], vocab[39_000], vocab[5] + " " + vocab[9], "zzzzqq")) {
            var hits = 0
            val ms = List(7) { val s = System.nanoTime(); hits = finder.find(text, q).size; (System.nanoTime() - s) / 1e6 }.sorted()
            println("%-24s %4d wyników  %.1f ms".format(text, hits, ms[3]))
        }
    }
}
