package pl.szybkatv

import android.app.AlertDialog
import android.content.DialogInterface
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.widget.EditText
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
import org.robolectric.shadows.ShadowDialog
import pl.szybkatv.core.*
import pl.szybkatv.data.*
import pl.szybkatv.ui.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** The TV guide from a download to a search result, on a real database and with made-up stations. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GuideTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val db get() = app.db
    private val h = 3600_000L
    private val now = System.currentTimeMillis()
    private val asked = ArrayList<String>()
    /** The body for an address; null means that the server fails. */
    private val pages = HashMap<String, String?>()
    private var onAsk: (String) -> Unit = {}
    private val all = Query(Query.ANY, Query.ALL, emptySet(), 0, 0, false)

    @Before fun start() {
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { x ->
            val u = x.request().url.toString(); synchronized(asked) { asked += u }; onAsk(u)
            if ("img.example" in u) return@Interceptor Response.Builder().request(x.request()).protocol(Protocol.HTTP_1_1).code(200).message("x").body(picture(u).toResponseBody("image/png".toMediaType())).build()
            val b = pages[u]
            Response.Builder().request(x.request()).protocol(Protocol.HTTP_1_1).code(if (b == null) 500 else 200).message("x").body(b.orEmpty().toResponseBody("text/plain".toMediaType())).build()
        }).build()
        Net.client = { client }; Net.halted = false
        Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, Vpn.State.CONFIRMED)
        app.settings.guideUrl = B
    }

    /** Made-up pictures: a landscape for a programme and a sign for a channel. */
    private fun picture(url: String): ByteArray {
        val logo = "logo" in url
        val b = Bitmap.createBitmap(640, 360, Bitmap.Config.ARGB_8888); val c = Canvas(b)
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        if (logo) { p.color = 0xFFE8B04A.toInt(); c.drawRoundRect(120f, 60f, 520f, 300f, 60f, 60f, p); p.color = 0xFF10203A.toInt(); p.textSize = 170f; p.textAlign = android.graphics.Paint.Align.CENTER; c.drawText("2", 320f, 240f, p) }
        else {
            p.shader = android.graphics.LinearGradient(0f, 0f, 0f, 360f, 0xFF1B2B6B.toInt(), 0xFFE07A5F.toInt(), android.graphics.Shader.TileMode.CLAMP); c.drawPaint(p); p.shader = null
            p.color = 0xFFF4E9CD.toInt(); c.drawCircle(470f, 110f, 48f, p); p.color = 0xFF141B33.toInt()
            c.drawPath(android.graphics.Path().apply { moveTo(0f, 360f); lineTo(180f, 170f); lineTo(330f, 300f); lineTo(450f, 220f); lineTo(640f, 360f); close() }, p)
        }
        return java.io.ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    }

    private fun list(vararg names: String) {
        File(Source.dir(app).apply { mkdirs() }, "t.m3u").writeText("#EXTM3U url-tvg=\"$A\"\n" + names.joinToString("") { n ->
            val film = "(" in n; val adult = n.startsWith("XXX")
            "#EXTINF:-1 ${if (n == "PL | Dwójka") "tvg-logo=\"https://img.example/logo\" " else ""}group-title=\"${if (film) "Filmy" else if (adult) "XXX" else if (n.startsWith("DE")) "DE | Kanaly" else if ("Ukryty" in n) "PL | Inne" else "PL | Kanaly"}\",$n\nhttp://h/${if (film) "movie/" else ""}${n.filter { it.isLetterOrDigit() }}.${if (film) "mp4" else "ts"}\n"
        })
        val s = db.sources().firstOrNull()?.id ?: db.addSource("t", false, "file:t.m3u", "", "", "")
        Importer(app, db, { _, _ -> true }) {}.run(db.source(s)!!)
    }

    private fun stamp(t: Long) = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(t))
    private class P(val channel: String, val title: String, val from: Double, val hours: Double = 2.0, val more: String = "")
    private fun xml(vararg p: P) = "<tv>" + p.map { it.channel }.distinct().joinToString("") { "<channel id=\"$it\"><display-name>$it</display-name></channel>" } +
        p.joinToString("") { "<programme start=\"${stamp(now + (it.from * h).toLong())}\" stop=\"${stamp(now + ((it.from + it.hours) * h).toLong())}\" channel=\"${it.channel}\"><title>${it.title}</title>${it.more}</programme>" } + "</tv>"
    private fun find(text: String, q: Query = all) = app.guide.search(text, q)
    private fun titles(text: String, q: Query = all) = find(text, q).map { it.title }

    @Test fun findsWhatIsOnAndWhatWillBe() {
        list("PL | Jedynka HD", "PL | Jedynka FHD", "PL | Dwojka")
        pages[A] = xml(P("Jedynka", "Żółty królik", -0.5, more = "<desc>O króliku.</desc><category>film</category><date>2019</date>"), P("Dwojka", "Żółty królik", 24.0), P("Jedynka", "Żółty królik", 90.0), P("Dwojka", "Żółty królik", -2.5), P("Dwojka", "Wiadomości", 1.0))
        app.guide.refresh()
        val a = find("zolty krolik").single()
        assertEquals("two qualities are one channel, and what has ended is gone", 3, a.showings.size); assertTrue(a.showings[0].on(now)); assertEquals("O króliku.", app.guide.text(a.showings[0]))
        assertEquals("a channel without details learns them from the other", Kind.MOVIE, a.kind); assertEquals(2019, a.year)
        assertEquals("a typo", listOf("Żółty królik"), titles("zolty krolk")); assertEquals("the beginning of a word", listOf("Żółty królik"), titles("żółty kró"))
        assertTrue(titles("kr").isEmpty()); assertTrue(titles("niczego takiego").isEmpty())
        assertTrue(app.guide.until() > now + 90 * h); assertEquals(3, app.guide.matched())
    }

    @Test fun kindsAndFilters() {
        list("PL | Jedynka")
        pages[A] = xml(P("Jedynka", "Gwiazda filmowa", 1.0, more = "<category>film</category>"), P("Jedynka", "Gwiazda serialowa odc. 1", 3.0, 1.0, "<category>serial</category>"),
            P("Jedynka", "Gwiazda serialowa odc. 2", 4.0, 1.0, "<category>serial</category>"), P("Jedynka", "Gwiazda programu", 5.0, more = "<category>magazyn</category>"), P("Jedynka", "Gwiazda nieznana", 7.0))
        app.guide.refresh()
        assertEquals(listOf("Gwiazda filmowa", "Gwiazda serialowa", "Gwiazda programu", "Gwiazda nieznana"), titles("gwiazda")); assertEquals(4, titles("gwiazda", all.with(Kind.LIVE)).size)
        assertEquals(listOf(Kind.MOVIE, 0), find("gwiazda", all.with(Kind.MOVIE)).map { it.kind }); assertEquals(listOf(Kind.SERIES, 0), find("gwiazda", all.with(Kind.SERIES)).map { it.kind })
    }

    @Test fun onlyChannelsTheViewerSees() {
        list("PL | Jedynka", "DE | Eins", "PL | Ukryty", "XXX Nocny")
        val p = listOf("Jedynka", "Eins", "Ukryty", "XXX Nocny").map { P(it, "Tajemnica", 1.0) }
        pages[A] = xml(*p.toTypedArray()); app.guide.refresh()
        fun seen(q: Query) = find("tajemnica", q).flatMap { it.showings }.map { it.channel }.toSet()
        val before = seen(all); assertTrue("$before", before.size == 3 && before.none { "Nocny" in it })
        db.hideCategory(db.categories(all).first { "Inne" in it.name }.id)
        assertEquals(2, seen(all).size); assertEquals(1, seen(Query(Query.ANY, Query.ALL, setOf("PL"), 0, 0, false)).size)
        app.settings.setPaused(db.sources()[0].id, true); app.changed()
        assertTrue("a switched-off account", seen(Home.query(app.settings).with(Query.ANY)).isEmpty())
    }

    @Test fun weekOnlyForVisibleChannels() {
        list("PL | Jedynka", "DE | Eins"); app.settings.regions = setOf("PL")
        pages[A] = xml(P("Jedynka", "Daleko", 100.0), P("Jedynka", "Za daleko", 200.0), P("Eins", "Weit", 100.0), P("Eins", "Nah", 10.0))
        app.guide.refresh()
        assertEquals(listOf("Daleko"), titles("daleko")); assertTrue(titles("weit").isEmpty()); assertEquals(listOf("Nah"), titles("nah"))
    }

    @Test fun secondSourceOnlyContinues() {
        list("PL | Jedynka")
        pages[A] = xml(P("Jedynka", "Pierwszy", 0.0), P("Jedynka", "Drugi", 2.0)); pages[B] = xml(P("Jedynka", "Pierwszy inaczej", 0.1), P("Jedynka", "Trzeci", 4.0), P("Jedynka", "Czwarty", 6.0))
        app.guide.refresh()
        val key = db.items(db.ids(all).toList()).single().key
        assertEquals(listOf("Pierwszy", "Drugi", "Trzeci", "Czwarty"), app.guide.range(listOf(key), now, now + 20 * h).getValue(key).map { it.title })
        assertEquals("Pierwszy", app.guide.now(listOf(key), now + h / 2).getValue(key).title); assertTrue(titles("pierwszy inaczej").isEmpty())
    }

    @Test fun interruptedDownloadGoesOn() {
        list("PL | Jedynka")
        pages[A] = xml(P("Jedynka", "Pierwszy", 0.0)); pages[B] = xml(P("Jedynka", "Drugi", 3.0))
        onAsk = { if (it == B) Net.halted = true }
        app.guide.refresh()
        assertEquals(listOf("Pierwszy"), titles("pierwszy")); assertTrue("the second one is still to do", app.guide.isStale)
        Net.halted = false; onAsk = {}; asked.clear()
        app.guide.refresh()
        assertEquals("the finished one is not downloaded again", listOf(B), asked); assertEquals(listOf("Drugi"), titles("drugi")); assertFalse(app.guide.isStale)
        app.guide.expire(); assertTrue(app.guide.isStale)
    }

    @Test fun failureKeepsOldData() {
        list("PL | Jedynka"); pages[A] = xml(P("Jedynka", "Pierwszy", 0.0)); pages[B] = null
        app.guide.refresh(); assertFalse("a failed source waits", app.guide.isStale)
        app.guide.expire(); pages[A] = null; app.guide.refresh(); assertEquals(listOf("Pierwszy"), titles("pierwszy"))
        app.guide.expire(); pages[A] = "<tv></tv>"; app.guide.refresh(); assertTrue(app.guide.matched() == 1)
        app.guide.expire(); pages[A] = xml(P("Jedynka", "Nowy", 0.0)); app.guide.refresh(); assertEquals(listOf("Nowy"), titles("nowy")); assertTrue("replaced", titles("pierwszy").isEmpty())
    }

    @Test fun withoutGuide() {
        assertTrue(titles("cokolwiek").isEmpty()); assertEquals(0L, app.guide.until()); assertEquals(0, app.guide.matched())
        app.guide.refresh(); assertTrue(asked.isEmpty())
    }

    @Test fun oldGuideLeavesTheMainDatabase() {
        list("PL | Jedynka"); pages[A] = xml(P("Jedynka", "Pierwszy", 0.0))
        db.writableDatabase.execSQL("INSERT INTO programme(src,channel,start,stop,title,descr) VALUES(0,'x',1,2,'a','b')")
        app.getSharedPreferences("x", 0); app.guide.refresh()
        assertFalse(db.dropOldGuide()); assertEquals("going back stays possible", 8, db.readableDatabase.version)
    }

    // ---------- Screen ----------

    private fun settle(n: Int = 40) = repeat(n) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50)) }
    private fun views(v: android.view.View): List<android.view.View> = listOf(v) + if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun dialog() = ShadowDialog.getLatestDialog() as AlertDialog

    private fun air(title: String) = find(title).first()

    @Test fun windowAfterOk() {
        list("PL | Jedynka", "PL | Dwojka", "Diuna (2021)")
        pages[A] = xml(P("Jedynka", "Diuna", 26.0, more = "<category>film</category><date>2021</date><desc>Piasek.</desc>"), P("Dwojka", "Diuna", 50.0), P("Jedynka", "Kabaret", 3.0), P("Dwojka", "Teraz leci", -0.5))
        app.guide.refresh()
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get(); settle()
        Play.airing(a, air("diuna")); settle()
        assertEquals("Obejrzyj z listy", dialog().getButton(DialogInterface.BUTTON_NEGATIVE).text.toString()); assertEquals("Włącz kanał teraz", dialog().getButton(DialogInterface.BUTTON_POSITIVE).text.toString())
        val text = views(dialog().window!!.decorView).mapNotNull { (it as? android.widget.TextView)?.text?.toString() }.joinToString("\n")
        assertTrue(text, "Piasek." in text && "Także:" in text && "Dwojka" in text)
        while (shadowOf(a).nextStartedActivity != null) Unit
        dialog().getButton(DialogInterface.BUTTON_NEUTRAL).performClick(); settle()
        shadowOf(a).nextStartedActivity.let { assertEquals(GuideActivity::class.java.name, it.component!!.className); assertEquals(air("diuna").showings[0].start, it.getLongExtra("at", 0)) }
        Play.airing(a, air("kabaret")); settle()
        assertNotEquals("not on the list", android.view.View.VISIBLE, dialog().getButton(DialogInterface.BUTTON_NEGATIVE).visibility)
        dialog().dismiss(); while (shadowOf(a).nextStartedActivity != null) Unit
        Play.airing(a, air("teraz leci")); settle()
        assertFalse("no question about one that is on", dialog().isShowing); assertEquals(PlayerActivity::class.java.name, shadowOf(a).nextStartedActivity?.component?.className)
    }

    /** SHOT=file saves the picture. */
    @Test fun results() {
        list("PL | Jedynka HD", "PL | Dwójka", "PL | Kino Polana HD", "PL | Serialowa", "Gwiezdny szlak (2021)", "Gwiezdna noc (2018)", "PL | Gwiezdna TV")
        pages[A] = xml(P("Jedynka", "Gwiezdny patrol", -1.0, 2.5, "<category>film</category><date>2019</date><desc>Załoga małego statku szuka drogi do domu.</desc><icon src=\"https://img.example/1\"/>"),
            P("Kino Polana", "Gwiezdny patrol", 25.0, 2.0, "<category>film</category><date>2019</date>"), P("Dwójka", "Gwiezdny patrol", 73.0, 2.0),
            P("Serialowa", "Gwiezdna przystań odc. 4", 2.0, 1.0, "<category>serial</category><desc>Nowa załoga.</desc>"), P("Serialowa", "Gwiezdna przystań odc. 5", 26.0, 1.0, "<category>serial</category>"),
            P("Dwójka", "Gwiezdne wieści", 5.0, 0.5, "<category>magazyn</category>"), P("Kino Polana", "Gwiezdny pył i inne bardzo długie tytuły", 98.0, 2.0, "<category>film</category>"), P("Dwójka", "Gwiezdna muzyka", 30.0))
        app.guide.refresh()
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get(); settle()
        val root = a.window.decorView
        views(root).filterIsInstance<EditText>().first { it.isShown }.setText("gwiezd"); settle(120)
        val grid = views(root).filterIsInstance<HitGrid>().single()
        val tiles = views(grid).filterIsInstance<Tile>()
        views(grid).firstOrNull { "W programie TV" in it.contentDescription?.toString().orEmpty() }!!.run { isFocusableInTouchMode = true; requestFocus() }; settle()
        System.getenv("SHOT")?.let { f ->
            val b = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888); root.draw(Canvas(b)); File(f).outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val said = tiles.map { it.contentDescription?.toString().orEmpty() }
        assertTrue("$said", said.any { "FILM, Gwiezdny patrol, Jedynka" in it && "teraz do" in it }); assertTrue("$said", said.any { "SERIAL, Gwiezdna przystań" in it })
        assertTrue("$said", said.any { it.startsWith("W programie TV, Gwiezdne wieści") })
        assertTrue(views(root).any { "Także:" in (it as? android.widget.TextView)?.text.toString() })
        for (t in tiles) assertTrue(t.width > 0 && t.right <= grid.width)
    }

    private companion object { const val A = "https://epg.example/a"; const val B = "https://epg.example/b" }
}
