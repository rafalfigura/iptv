package pl.szybkatv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Before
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** Photos of the cast in the details and in the search. Everything here is made up; SHOTS=directory saves pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CastTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val db get() = app.db
    private val asked = CopyOnWriteArrayList<String>()
    private var works = true
    /** While set, the internet does not answer. */
    @Volatile private var gate: java.util.concurrent.CountDownLatch? = null
    private val long = "Załoga małego statku wyrusza w podróż, która miała trwać tydzień. Po awarii napędu trafia na nieznaną planetę i musi znaleźć drogę do domu. ".repeat(6).trim()
    private val cast = listOf("Anna Przykładowa" to "Kapitan Lena", "Jan Zmyślony" to "Mechanik", "Ewa Nieistniejąca" to "Doktor Róg", "Piotr Wymyślny" to "Nawigator", "Zofia Fikcyjna" to "Głos statku",
        "Adam Niebyły" to "Admirał", "Olga Umowna" to "Ida", "Marek Pozorny" to "Strażnik", "Iga Zmyślona" to "Pilotka", "Jerzy Bajeczny" to "Kucharz")
    private val old = "1|Anna Przykładowa|\n2|Jan Zmyślony|\n3|Ewa Nieistniejąca|"

    /** The fourth person has no photo. */
    private fun answer(url: okhttp3.HttpUrl): ByteArray? {
        if (!works) return null
        if (url.host == "image.tmdb.org") return face(url.encodedPath.filter(Char::isDigit).takeLast(1).toInt())
        val path = url.encodedPath
        return when {
            "/search/movie" in path -> """{"results":[{"id":5,"title":"Gwiezdna noc","release_date":"2018-01-01"}]}"""
            "/search/tv" in path -> """{"results":[{"id":6,"name":"Gwiezdna przystan","first_air_date":"2020-01-01"}]}"""
            path.endsWith("/movie/5") || path.endsWith("/tv/6") -> """{"id":5,"overview":"$long","runtime":112,"vote_average":7.4,"genres":[{"name":"Przygodowy"}],"credits":{"cast":[""" +
                cast.withIndex().joinToString(",") { (n, p) -> """{"id":${n + 1},"name":"${p.first}","character":"${p.second}","profile_path":${if (n == 3) "null" else "\"/osoba$n.jpg\""}}""" } + "]}}"
            else -> null
        }?.toByteArray()
    }
    private fun face(n: Int): ByteArray {
        val b = Bitmap.createBitmap(185, 278, Bitmap.Config.ARGB_8888); val c = Canvas(b); val p = Paint(Paint.ANTI_ALIAS_FLAG)
        c.drawColor(Color.HSVToColor(floatArrayOf(n * 36f, 0.35f, 0.6f))); p.color = 0xFFE8D8CC.toInt()
        c.drawCircle(92f, 105f, 48f, p); c.drawOval(12f, 175f, 172f, 400f, p)
        return ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }.toByteArray()
    }

    @Before fun start() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { x ->
            asked += x.request().url.toString()
            gate?.await(60, java.util.concurrent.TimeUnit.SECONDS)
            val b = answer(x.request().url)
            Response.Builder().request(x.request()).protocol(Protocol.HTTP_1_1).code(if (b == null) 500 else 200).message("x").body((b ?: ByteArray(0)).toResponseBody("application/json".toMediaType())).build()
        }).build()
        Net.client = { client }; Net.halted = false
        Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, Vpn.State.CONFIRMED)
        app.settings.guideUrl = ""; app.settings.wikidata = false
        app.tmdb.clear(); app.tmdb.use("0123456789abcdef".repeat(2))
        fun line(group: String, name: String, path: String) = "#EXTINF:-1 group-title=\"$group\",$name\nhttp://h/$path\n"
        File(Source.dir(app).apply { mkdirs() }, "t.m3u").writeText("#EXTM3U\n" + line("Filmy", "Gwiezdna noc (2018)", "movie/2.mp4") +
            (1..4).flatMap { s -> (1..4).map { e -> line("Seriale", "Gwiezdna przystan S0${s}E0$e", "series/$s$e.mp4") } }.joinToString(""))
        val s = db.addSource("t", false, "file:t.m3u", "", "", "")
        Importer(app, db, { _, _ -> true }) {}.run(db.source(s)!!)
    }

    private fun remember(i: Item, people: String) = db.writableDatabase.execSQL("INSERT OR REPLACE INTO meta VALUES(?,?,?,?,?,?,?)", arrayOf<Any>(i.key, long, "Przygodowy", people, "", "", System.currentTimeMillis()))
    private fun one(name: String) = db.items(db.ids(Query(Query.ANY, Query.ALL, emptySet(), 0, 0, false)).toList()).single { name in it.name }
    private fun settle(n: Int = 12) = repeat(n) { Thread.sleep(15); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)) }
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun <T : Activity> open(c: Class<T>, id: Long = -1): T = Robolectric.buildActivity(c, android.content.Intent(app, c).putExtra("id", id)).setup().get().also { settle(60) }
    private fun people(a: Activity) = views(a.window.decorView).filterIsInstance<PersonTile>().filter { it.isShown }
    private fun picture(t: PersonTile) = PersonTile::class.java.getDeclaredField("picture").apply { isAccessible = true }.get(t) as Bitmap?
    private fun shot(a: Activity, name: String) {
        val v = a.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        val o = ByteArrayOutputStream(); b.compress(Bitmap.CompressFormat.PNG, 100, o)
        java.util.Base64.getEncoder().encodeToString(o.toByteArray()).chunked(4000).forEach { println("SHOT $name $it") }
    }

    @Test fun storedPeople() {
        val l = listOf(Person(1, "Anna Przykładowa", "Lena", "/a.jpg"), Person(2, "Jan Zmyślony", "", ""), Person(0, "Ewa"))
        val text = Person.text(l)
        assertEquals("1|Anna Przykładowa|Lena|/a.jpg\n2|Jan Zmyślony||\n0|Ewa|", text)
        assertEquals(listOf("/a.jpg", "", null), Person.list(text).map { it.photo }); assertEquals(listOf("tmdbp:/a.jpg", "", ""), Person.list(text).map { it.picture })
        assertEquals("cast from 0.1.6", listOf(null, null, null), Person.list(old).map { it.photo })
        assertEquals(listOf("AP", "JZ", "E"), l.map { it.initials }); assertEquals("", Person(0, " ").initials)
    }

    @Test fun filmDetails() {
        val film = one("Gwiezdna noc"); remember(film, old)
        val a = open(DetailActivity::class.java, film.id); shot(a, "obsada-film")
        val p = people(a); assertEquals(cast.size, p.size)
        assertEquals("Anna Przykładowa, Kapitan Lena", "${p[0].contentDescription}")
        assertNotNull(picture(p[0])); assertNull("initials", picture(p[3]))
        assertTrue(asked.filter { "image.tmdb.org" in it }.let { l -> l.isNotEmpty() && l.all { "/w185/" in it } })
        assertTrue("the whole row is on screen", Rect().let { p[0].getGlobalVisibleRect(it) && it.height() == p[0].height })
        assertEquals("the photos are stored", "/osoba0.jpg", app.infos.saved(film.key)!!.people[0].photo)
        // The second time nothing is asked.
        asked.clear(); open(DetailActivity::class.java, film.id); assertEquals(emptyList<String>(), asked.filter { "tmdb" in it })
        while (shadowOf(a).nextStartedActivity != null) Unit
        p[1].performClick(); shadowOf(a).nextStartedActivity.let { assertEquals("Jan Zmyślony", it.getStringExtra("person")); assertEquals(2, it.getIntExtra("personId", 0)) }
    }

    @Test fun namesStayWithoutPhotos() {
        val film = one("Gwiezdna noc"); remember(film, old)
        fun names(a: Activity) = views(a.window.decorView).filterIsInstance<Button>().filter { it.isShown }.map { "${it.text}" }
        works = false
        open(DetailActivity::class.java, film.id).let { assertTrue(people(it).isEmpty()); assertTrue("${names(it)}", "Jan Zmyślony" in names(it)) }
        assertNull("still to be asked about", app.infos.saved(film.key)!!.people[0].photo)
        works = true; app.tmdb.use("")
        open(DetailActivity::class.java, film.id).let { assertTrue(people(it).isEmpty()); assertTrue("Jan Zmyślony" in names(it)) }
    }

    /** What part of the episodes of a season shows, 0 to 1; the selected tile is drawn larger. */
    private fun seen(a: Activity, season: Int): Float {
        val t = views(a.window.decorView).filterIsInstance<Tile>().firstOrNull { (it.tag as? Episode)?.season == season } ?: return 0f
        val r = Rect(); return if (t.getGlobalVisibleRect(r)) r.height() / (t.height * t.scaleY) else 0f
    }

    @Test fun nextSeasonIsHalfVisible() {
        val a = open(DetailActivity::class.java, one("Gwiezdna przystan").id); shot(a, "obsada-serial")
        assertEquals(cast.size, people(a).size)
        assertEquals(1f, seen(a, 1), 0.01f); assertEquals("season 2: ${seen(a, 2)}", 0.5f, seen(a, 2), 0.15f)
        fun focused() = a.window.decorView.findFocus()
        assertEquals(1, (focused().tag as Episode).season)
        // One season down: it is whole, and the one after it is cut the same way.
        focused().focusSearch(View.FOCUS_DOWN).requestFocus(); settle(30); shot(a, "obsada-serial-sezon-2")
        assertEquals(2, (focused().tag as Episode).season); assertEquals(1f, seen(a, 2), 0.01f); assertEquals("season 3: ${seen(a, 3)}", 0.5f, seen(a, 3), 0.15f)
        // Up from the first season is the cast, because that is what stands there.
        focused().focusSearch(View.FOCUS_UP).requestFocus(); settle(30); assertEquals(1, (focused().tag as Episode).season)
        focused().focusSearch(View.FOCUS_UP).requestFocus(); settle(); assertTrue("${focused()}", focused() is PersonTile); shot(a, "obsada-serial-wybrana-osoba")
    }

    @Test fun searchPanel() {
        val a = open(MainActivity::class.java)
        views(a.window.decorView).filterIsInstance<EditText>().first { it.isShown }.setText("gwiezd"); settle(80)
        val grid = views(a.window.decorView).filterIsInstance<HitGrid>().single()
        for ((name, file) in listOf("Gwiezdna noc" to "obsada-wyszukiwarka-film", "Gwiezdna przystan" to "obsada-wyszukiwarka-serial")) {
            views(grid).filterIsInstance<Tile>().first { name in "${it.contentDescription}" }.let { it.isFocusableInTouchMode = true; assertTrue(it.requestFocus()) }
            settle(60); shot(a, file)
            val p = people(a); assertEquals(cast.size, p.size); assertNotNull(picture(p[0]))
            val panel = views(a.window.decorView).filterIsInstance<Flow>().single().parent as ViewGroup; val plot = panel.getChildAt(2) as TextView
            val r = Rect(); assertTrue(p[0].getGlobalVisibleRect(r)); assertEquals("the whole photo", p[0].height, r.height())
            assertTrue("the description stays: ${plot.maxLines}", plot.maxLines >= 4)
        }
    }

    private fun ghosts(a: Activity) = views(a.window.decorView).filterIsInstance<Shimmer>().count { it.isShown }
    private fun texts(a: Activity) = views(a.window.decorView).filterIsInstance<TextView>().filter { it.isShown }.map { "${it.text}" }
    private fun shut() { gate = java.util.concurrent.CountDownLatch(1) }
    private fun answer() { gate!!.countDown(); gate = null; settle(80) }

    @Test fun shapesWhileDetailsLoad() {
        shut()
        val a = open(DetailActivity::class.java, one("Gwiezdna noc").id); shot(a, "shimmer-film")
        assertEquals("description and cast", 2, ghosts(a)); assertTrue(people(a).isEmpty())
        one("Gwiezdna przystan").let { shot(open(DetailActivity::class.java, it.id), "shimmer-serial") }
        answer(); assertEquals(0, ghosts(a)); assertEquals(cast.size, people(a).size); assertTrue(long in texts(a))
        // What is stored needs no shapes, and without an answer they do not stay.
        assertEquals(0, ghosts(open(DetailActivity::class.java, one("Gwiezdna noc").id)))
        works = false; assertEquals(0, ghosts(open(DetailActivity::class.java, one("Gwiezdna przystan").id)))
    }

    @Test fun shapesWhileSearching() {
        shut()
        val a = open(MainActivity::class.java)
        val field = views(a.window.decorView).filterIsInstance<EditText>().first { it.isShown }
        field.setText("qwxz"); settle(80); shot(a, "shimmer-szukanie")
        assertEquals("results and the preview", 2, ghosts(a)); assertTrue("${texts(a)}", texts(a).none { "Nic nie pasuje" in it || it == "Obsada" })
        answer(); assertEquals(0, ghosts(a)); assertTrue("${texts(a)}", "Nic nie pasuje do „qwxz”." in texts(a))
        // The playlist answers by itself; the internet still looks for more and for the description.
        shut(); field.setText("gwiezd"); settle(80); shot(a, "shimmer-podglad")
        assertEquals("the strip, the description and the cast", 3, ghosts(a)); assertTrue("${texts(a)}", "Obsada" !in texts(a))
        answer(); assertEquals(0, ghosts(a)); assertEquals(cast.size, people(a).size)
        // A text too short for the internet ends with our own database.
        works = false; field.setText("qx"); settle(80); assertEquals(0, ghosts(a)); assertTrue("${texts(a)}", texts(a).any { "Nic nie pasuje" in it })
    }
}
