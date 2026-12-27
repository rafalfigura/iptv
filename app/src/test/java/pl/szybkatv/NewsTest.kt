package pl.szybkatv

import android.app.Activity
import android.app.AlertDialog
import android.content.DialogInterface
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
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
import org.robolectric.shadows.ShadowDialog
import pl.szybkatv.core.EpisodeText
import pl.szybkatv.core.Kind
import pl.szybkatv.data.*
import pl.szybkatv.ui.*
import java.io.File
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList

/** The list of channels over the picture, descriptions of episodes, ratings and opening from stored data. Everything here is made up; SHOTS=directory saves pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "pl-w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NewsTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val db get() = app.db
    private val asked = CopyOnWriteArrayList<String>()
    private var works = true
    private var count = 3
    private var account = 0L

    private fun answer(url: String): String? = if (!works) null else when {
        "action=get_series_info" in url -> """{"info":{"plot":"Opis serialu.","genre":"Przygodowy"},"episodes":{"1":[""" + (1..count).joinToString(",") { n ->
            """{"id":"10$n","episode_num":$n,"title":"Odcinek $n","container_extension":"mkv","info":{"plot":"Opis odcinka $n.","releasedate":"2024-01-${10 + n}","duration_secs":${2700 + n * 60}}}""" } + "]}}"
        "action=get_vod_info" in url -> """{"info":{"plot":"Opis filmu z konta.","genre":"Dramat"}}"""
        else -> null
    }

    @Before fun start() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { x ->
            asked += x.request().url.toString()
            val b = answer(x.request().url.toString())
            Response.Builder().request(x.request()).protocol(Protocol.HTTP_1_1).code(if (b == null) 500 else 200).message("x").body(b.orEmpty().toResponseBody("application/json".toMediaType())).build()
        }).build()
        Net.client = { client }; Net.halted = false
        Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, Vpn.State.CONFIRMED)
        app.settings.guideUrl = ""; app.episodes.clear()
        fun line(group: String, name: String, path: String) = "#EXTINF:-1 group-title=\"$group\",$name\nhttp://h/$path\n"
        File(Source.dir(app).apply { mkdirs() }, "t.m3u").writeText("#EXTM3U\n" + (1..40).joinToString("") { line("PL | Kanaly", "PL | Kanal Testowy $it", "$it.ts") } +
            line("Filmy", "Gwiezdna noc (2018)", "movie/1.mp4") + line("Seriale", "Gwiezdna przystan S01E01", "series/1.mp4"))
        val s = db.addSource("t", false, "file:t.m3u", "", "", "")
        Importer(app, db, { _, _ -> true }) {}.run(db.source(s)!!)
        // The same film and series, but as an account would give them: known by a number, and asked about on the server.
        account = db.addSource("k", true, "http://konto.example", "u", "p", "")
        db.writableDatabase.execSQL("UPDATE item SET source=$account,rating=7.84,url='55' WHERE kind IN (1,2)")
        db.regrouped()
    }

    private fun ofKind(k: Int) = db.items(db.ids(Query(k, Query.ALL, emptySet(), 0, 0, false)).toList())
    private fun settle(n: Int = 20) = repeat(n) { Thread.sleep(15); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)) }
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun texts(v: View) = views(v).filterIsInstance<TextView>().filter { it.isShown }.map { "${it.text}" }
    private fun details(id: Long) = Robolectric.buildActivity(DetailActivity::class.java, android.content.Intent(app, DetailActivity::class.java).putExtra("id", id)).setup().get().also { settle(40) }
    private fun shot(v: View, name: String) {
        val dir = System.getenv("SHOTS") ?: return
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File(dir).mkdirs(); File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun lineOfAnEpisode() {
        assertEquals("19 stycznia 2024  ·  48 min", EpisodeText.line("2024-01-19", EpisodeText.minutes(2880, "")))
        assertEquals("5 maja 2020", EpisodeText.line("2020-05-05 00:00:00", 0))
        assertEquals("", EpisodeText.line("0000-00-00", 0)); assertEquals("", EpisodeText.date("19/01/2024")); assertEquals("", EpisodeText.date("2024-13-01"))
        assertEquals(48, EpisodeText.minutes(0, "00:48:10")); assertEquals(0, EpisodeText.minutes(0, "00:00:00")); assertEquals(0, EpisodeText.minutes(0, "nieznany"))
    }

    @Test fun ratingOfAFilm() {
        val film = ofKind(Kind.MOVIE).single()
        assertEquals("7,8", Tile.rating(film))
        db.writableDatabase.execSQL("UPDATE item SET rating=0 WHERE kind=1"); assertEquals("", Tile.rating(ofKind(Kind.MOVIE).single()))
        db.writableDatabase.execSQL("UPDATE item SET rating=87 WHERE kind=1"); assertEquals("not on the scale to 10", "", Tile.rating(ofKind(Kind.MOVIE).single()))
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val t = Tile(app, a, Look.POSTER, a.dp(113)); t.bind(film)
        assertTrue("${t.contentDescription}", "ocena 7,8" in t.contentDescription)
        a.setContentView(t, ViewGroup.LayoutParams(a.dp(113), a.dp(199))); settle(); shot(t, "nowe-ocena")
        t.bind(ofKind(Kind.LIVE).first()); assertFalse("ocena" in t.contentDescription)
    }

    @Test fun descriptionOfAnEpisode() {
        val a = details(ofKind(Kind.SERIES).single().id)
        val tile = views(a.window.decorView).filterIsInstance<Tile>().first { it.isShown && (it.tag as? Episode)?.number == 2 }
        tile.performLongClick(); settle()
        val d = ShadowDialog.getLatestDialog() as AlertDialog
        val all = texts(d.window!!.decorView)
        assertTrue("$all", all.any { "12 stycznia 2024  ·  47 min" in it && "Opis odcinka 2." in it })
        assertEquals("Odtwórz", "${d.getButton(DialogInterface.BUTTON_POSITIVE).text}"); shot(d.window!!.decorView, "nowe-opis-odcinka")
        d.getButton(DialogInterface.BUTTON_POSITIVE).let { assertTrue("${d.window!!.decorView.findFocus()} ${it.isInTouchMode} ${it.isFocusable} ${it.isEnabled} ${it.isShown} ${it.width}", it.isFocused) }
        d.getButton(DialogInterface.BUTTON_POSITIVE).performClick(); settle()
        assertEquals("S1 O2", PlayQueue.peek(PlayQueue.index)!!.episode)
    }

    /** The second time the stored list shows although the server is silent, and a choice made on it plays the right episode after the list has changed. */
    @Test fun seriesOpensFromStoredData() {
        val show = ofKind(Kind.SERIES).single()
        assertNull(Play.saved(app, show)); assertEquals(3, Play.fetch(app, show).details!!.episodes.size)
        val s = Play.saved(app, show)!!
        assertTrue(s.fresh); assertEquals(3, s.details.episodes.size); assertEquals("Opis odcinka 1.", s.details.episodes[0].plot)
        works = false
        val a = details(show.id)
        assertEquals(3, views(a.window.decorView).filterIsInstance<Tile>().count { it.isShown && it.tag is Episode })
        works = true; count = 4
        val b = details(show.id)
        assertEquals("the server adds a new episode", 4, views(b.window.decorView).filterIsInstance<Tile>().count { it.isShown && it.tag is Episode })
    }

    /** OK on a series asks the server only when today's list has nothing more to watch. */
    @Test fun seriesPlaysFromTodaysList() {
        val show = ofKind(Kind.SERIES).single(); val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val eps = Play.fetch(app, show).details!!.episodes; asked.clear()
        Play.click(a, show); settle()
        assertEquals("S1 O1", PlayQueue.peek(PlayQueue.index)!!.episode); assertTrue("$asked", asked.none { "get_series_info" in it })
        for (e in eps) { db.saveProgress(e.key, 1_000_000, 1_000_000); db.markPlayed(e.key); Thread.sleep(5) }
        count = 4
        Play.click(a, show); settle(40)
        assertTrue("$asked", asked.any { "get_series_info" in it }); assertEquals("S1 O4", PlayQueue.peek(PlayQueue.index)!!.episode)
    }

    @Test fun filmOpensFromStoredData() {
        val film = ofKind(Kind.MOVIE).single()
        assertTrue("Opis filmu z konta." in texts(details(film.id).window.decorView))
        works = false; asked.clear()
        val all = texts(details(film.id).window.decorView)
        assertTrue("$all", "Opis filmu z konta." in all); assertTrue("$asked", asked.none { "get_vod_info" in it }); assertFalse("$all", "Wczytuję…" in all)
    }

    @Test fun listOfChannels() {
        val ids = ofKind(Kind.LIVE).map { it.id }.toLongArray(); assertEquals(40, ids.size)
        PlayQueue.live(ids, 3)
        val control = Robolectric.buildActivity(PlayerActivity::class.java).setup(); val a = control.get(); settle()
        val ui = PlayerActivity::class.java.getDeclaredField("ui").apply { isAccessible = true }.get(a) as PlayerUi
        fun key(code: Int, action: Int, repeat: Int = 0) = a.dispatchKeyEvent(KeyEvent(0, 0, action, code, repeat))
        fun press(code: Int) { key(code, KeyEvent.ACTION_DOWN); key(code, KeyEvent.ACTION_UP); settle() }
        assertFalse(ui.channels.isOpen)
        press(KeyEvent.KEYCODE_DPAD_RIGHT)
        assertTrue(ui.channels.isOpen); assertEquals(3, ui.channels.at); assertEquals(PlayerUi.Mode.HIDDEN, ui.mode)
        val names = texts(ui.channels); val first = db.item(ids[3])!!.name
        assertTrue("$names", first in names && "Kanały" in names)
        press(KeyEvent.KEYCODE_DPAD_DOWN); press(KeyEvent.KEYCODE_DPAD_DOWN); assertEquals(5, ui.channels.at); assertEquals("only chosen, not turned on", 3, PlayQueue.index)
        shot(a.window.decorView, "nowe-lista-kanalow")
        press(KeyEvent.KEYCODE_DPAD_CENTER)
        assertFalse(ui.channels.isOpen); assertEquals(5, PlayQueue.index); assertNotEquals("the released OK does nothing more", PlayerUi.Mode.FULL, ui.mode)
        // Left and Back close it and change nothing; a held left does not jump to the previous channel.
        press(KeyEvent.KEYCODE_DPAD_RIGHT); key(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.ACTION_DOWN)
        repeat(20) { key(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.ACTION_DOWN, it + 1) }; key(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.ACTION_UP); settle()
        assertFalse(ui.channels.isOpen); assertEquals(5, PlayQueue.index)
        press(KeyEvent.KEYCODE_DPAD_RIGHT); press(KeyEvent.KEYCODE_BACK); assertFalse(ui.channels.isOpen); assertFalse(a.isFinishing); assertEquals(5, PlayQueue.index)
        // Round the end with a press, but a held key stops at it.
        press(KeyEvent.KEYCODE_DPAD_RIGHT); repeat(60) { key(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.ACTION_DOWN, it + 1) }; assertEquals(0, ui.channels.at)
        press(KeyEvent.KEYCODE_DPAD_UP); assertEquals(39, ui.channels.at)
        assertTrue(db.item(ids[39])!!.name in texts(ui.channels))
        control.pause().stop().destroy()
    }
}
