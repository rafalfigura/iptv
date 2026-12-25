package pl.szybkatv

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import pl.szybkatv.data.*
import java.io.File

/** Measures the TV guide on a copy of a real database. Run by hand: GUIDE_DB is the copy, GUIDE_OWN the guide of the accounts, GUIDE_EXTRA the additional one (both gzipped). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class GuideBench {
    @Test fun guide() {
        val copy = System.getenv("GUIDE_DB"); assumeTrue(copy != null)
        val context = RuntimeEnvironment.getApplication()
        val file = context.getDatabasePath("tv.db").apply { parentFile!!.mkdirs() }
        File(copy!!).copyTo(file, true)
        val own = File(System.getenv("GUIDE_OWN")!!).readBytes(); val extra = File(System.getenv("GUIDE_EXTRA")!!).readBytes()
        Net.client = { OkHttpClient.Builder().addInterceptor(Interceptor { x ->
            Response.Builder().request(x.request()).protocol(Protocol.HTTP_1_1).code(200).message("x").body((if (x.request().url.host == "extra.example") extra else own).toResponseBody("application/gzip".toMediaType())).build()
        }).build() }
        Net.halted = false
        val db = Db(context); val settings = Settings(context); settings.regions = setOf("PL"); settings.guideUrl = "https://extra.example/x"
        Net::class.java.declaredFields.firstOrNull { it.name == "guard" }?.let { it.isAccessible = true; it.set(Net, {}) }
        val guide = Guide(context, db, settings)
        fun ms(f: () -> Unit) = System.nanoTime().let { f(); (System.nanoTime() - it) / 1_000_000 }
        if (System.getenv("GUIDE_MERGE") != null) {
            fun groups() = db.readableDatabase.rawQuery("SELECT v.item,i.kind,i.name,i.year FROM version v JOIN item i ON i.id=v.item", null).use { c -> List(c.count) { c.moveToNext(); c.getInt(1) } }.groupingBy { it }.eachCount()
            println("BENCH pozycje w grupach przed ${groups()}")
            println("BENCH łączenie ${ms { db.writableDatabase.let { d -> d.beginTransaction(); db.regroup(d); d.setTransactionSuccessful(); d.endTransaction() } }} ms, po ${groups()}")
            return
        }
        println("BENCH kanały ${db.ids(Query(0, Query.ALL, emptySet(), 0, 0, true)).size}, konta ${db.sources().size}")
        println("BENCH pierwszy zapis ${ms { guide.refresh() }} ms, z programem ${guide.matched()}, sięga ${(guide.until() - System.currentTimeMillis()) / 3600_000} h")
        guide.javaClass.methods.firstOrNull { it.name == "expire" }?.invoke(guide) ?: run { settings.guideAt = 0 }
        println("BENCH ponowny zapis ${ms { guide.refresh() }} ms")
        for (n in listOf("tv.db", "guide.db")) for (s in listOf("", "-wal")) context.getDatabasePath(n + s).let { if (it.exists()) println("BENCH $n$s ${it.length() / 1024} kB") }
        android.database.sqlite.SQLiteDatabase.openDatabase(context.getDatabasePath(if (context.getDatabasePath("guide.db").exists()) "guide.db" else "tv.db").path, null, 1).use { d -> d.rawQuery("SELECT COUNT(*) FROM programme", null).use { it.moveToFirst(); println("BENCH pozycji ${it.getInt(0)}") } }
        val q = Query(Query.ANY, Query.ALL, setOf("PL"), 0, 0, false)
        for (text in listOf("film", "wia", "wiadomości", "kevin", "kevn sam", "harry potter", "sport", "na wspolnej", "zzzzqq")) {
            var l = emptyList<pl.szybkatv.core.Airing>()
            val first = ms { l = guide.search(text, q) }
            println("BENCH %-13s %3d tytułów %4d emisji  pierwszy raz %d ms, potem %d ms".format(text, l.size, l.sumOf { it.showings.size }, first, List(7) { ms { guide.search(text, q) } }.sorted()[3]) + "  " + l.take(4).map { it.title + "/" + it.kind })
        }
        val keys = db.items(db.ids(Query(0, Query.ALL, setOf("PL"), 0, 0, false)).toList().take(400)).map { it.key }
        val now = System.currentTimeMillis()
        println("BENCH teraz na 40 kanałach ${List(9) { i -> ms { guide.now(keys.drop(i * 40).take(40)) } }.sorted()[4]} ms, siatka 10 kanałów ${List(9) { i -> ms { guide.range(keys.drop(i * 10).take(10), now, now + 36 * 3600_000L) } }.sorted()[4]} ms, kanały z programem ${List(5) { ms { guide.have() } }.sorted()[2]} ms")
    }
}
