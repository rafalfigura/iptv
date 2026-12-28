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
import org.robolectric.shadows.ShadowDialog
import pl.szybkatv.core.Airings
import pl.szybkatv.core.Kind
import pl.szybkatv.data.*
import pl.szybkatv.ui.*
import java.io.File
import java.text.SimpleDateFormat
import java.time.Duration
import java.util.Date
import java.util.Locale

/** The same things can be done with an item wherever it is shown. Everything here is made up; SHOTS=directory saves pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "pl-w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ActionsTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val db get() = app.db
    private val h = 3600_000L
    private val now = System.currentTimeMillis()
    private val all = Query(Query.ANY, Query.ALL, emptySet(), 0, 0, false)
    private val long = "Załoga małego statku wyrusza w podróż, która miała trwać tydzień. Po awarii napędu trafia na nieznaną planetę i musi znaleźć drogę do domu. ".repeat(5).trim()

    @Before fun start() {
        // A remote, not a finger: in touch mode buttons and tiles do not take the selection.
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { x ->
            val u = x.request().url.toString()
            val b = if (u == A) guide() else null
            Response.Builder().request(x.request()).protocol(Protocol.HTTP_1_1).code(if (b == null) 500 else 200).message("x").body(b.orEmpty().toResponseBody("text/plain".toMediaType())).build()
        }).build()
        Net.client = { client }; Net.halted = false
        Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, Vpn.State.CONFIRMED)
        app.settings.guideUrl = ""
        fun line(group: String, name: String, path: String) = "#EXTINF:-1 group-title=\"$group\",$name\nhttp://h/$path\n"
        File(Source.dir(app).apply { mkdirs() }, "t.m3u").writeText("#EXTM3U url-tvg=\"$A\"\n" + line("PL | Kanaly", "PL | Gwiezdna Jedynka", "1.ts") + line("PL | Kanaly", "PL | Gwiezdna Dwojka", "2.ts") + line("PL | Kino", "PL | Gwiezdne Kino", "3.ts") +
            line("Filmy", "Gwiezdny szlak (2021)", "movie/1.mp4") + line("Filmy", "Gwiezdna noc (2018)", "movie/2.mp4") +
            (1..2).flatMap { s -> (1..4).map { e -> line("Seriale", "Gwiezdna przystan S0${s}E0$e", "series/$s$e.mp4") } }.joinToString(""))
        val s = db.addSource("t", false, "file:t.m3u", "", "", "")
        Importer(app, db, { _, _ -> true }) {}.run(db.source(s)!!)
        app.guide.refresh()
        for (i in items().filter { it.kind != Kind.LIVE }) db.writableDatabase.execSQL("INSERT OR REPLACE INTO meta VALUES(?,?,?,?,?,?,?)",
            arrayOf<Any>(i.key, long, "Przygodowy  •  1 godz. 52 min", "1|Anna Przykładowa|\n2|Jan Zmyślony|\n3|Ewa Nieistniejąca|", "", "", now))
    }

    private fun stamp(t: Long) = SimpleDateFormat("yyyyMMddHHmmss Z", Locale.ROOT).format(Date(t))
    private fun guide(): String {
        fun p(channel: String, title: String, from: Double, hours: Double, more: String) = "<programme start=\"${stamp(now + (from * h).toLong())}\" stop=\"${stamp(now + ((from + hours) * h).toLong())}\" channel=\"$channel\"><title>$title</title>$more</programme>"
        return "<tv>" + listOf("Gwiezdna Jedynka", "Gwiezdna Dwojka", "Gwiezdne Kino").joinToString("") { "<channel id=\"$it\"><display-name>$it</display-name></channel>" } +
            p("Gwiezdna Jedynka", "Gwiezdny szlak", -0.5, 2.0, "<category>film</category><date>2021</date><desc>Opis filmu z programu.</desc>") + p("Gwiezdna Jedynka", "Wieczorne wieści", 1.5, 1.0, "<category>magazyn</category><desc>Opis wieści.</desc>") +
            p("Gwiezdna Dwojka", "Kabaret", 0.5, 1.0, "<category>magazyn</category>") + p("Gwiezdne Kino", "Koncert", 0.2, 2.0, "") + "</tv>"
    }

    private fun items() = db.items(db.ids(all).toList())
    private fun one(name: String) = items().single { name in it.name }
    private fun settle(n: Int = 12) = repeat(n) { Thread.sleep(15); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50)) }
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun <T : Activity> open(c: Class<T>, id: Long = -1): T = Robolectric.buildActivity(c, android.content.Intent(app, c).putExtra("id", id)).setup().get().also { settle(30) }
    private fun dialog() = ShadowDialog.getLatestDialog() as AlertDialog
    private fun names(d: AlertDialog = dialog()) = shadowOf(d).items.map { "$it" }
    private fun choose(name: String, d: AlertDialog = dialog()) { shadowOf(d).clickOnItem(names(d).indexOf(name).also { assertTrue("$name in ${names(d)}", it >= 0) }); settle() }
    private fun text(d: AlertDialog = dialog()) = views(d.window!!.decorView).mapNotNull { (it as? TextView)?.text?.toString() }.joinToString("\n")
    private fun started(a: Activity) = generateSequence { shadowOf(a).nextStartedActivity }.lastOrNull()
    private fun button(a: Activity, name: String) = views(a.window.decorView).filterIsInstance<Button>().first { it.isShown && "${it.text}" == name }
    private fun focus(v: View) { v.isFocusableInTouchMode = true; assertTrue(v.requestFocus()) }
    /** Robolectric gives its own answer to Activity.getCurrentFocus. */
    private fun focused(a: Activity): View? = a.window.decorView.findFocus()
    private fun shot(a: Activity, name: String) = shot(a.window.decorView, name)
    private fun shot(v: View, name: String) {
        val dir = System.getenv("SHOTS") ?: return
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File(dir).mkdirs(); File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // --- 1 and 7: the menu ---

    @Test fun menuStartsWithPlaying() {
        val a = open(Activity::class.java); var changed = 0
        fun menu(i: Item, more: (Item) -> Unit = { Play.menu(a, it) { changed++ } }): List<String> { more(i); settle(); return names() }
        val hide = { i: Item -> "Ukryj kategorię „${db.categoryOf(i.id)!!.name}”" }
        val film = one("Gwiezdna noc"); val show = one("Gwiezdna przystan"); val tv = one("Jedynka")
        assertEquals(listOf("Odtwórz", "Szczegóły", "Dodaj do ulubionych", "Dodaj do „Do obejrzenia”", hide(film)), menu(film))
        assertEquals(listOf("Odtwórz", "Szczegóły i odcinki", "Dodaj do ulubionych", "Dodaj do „Do obejrzenia”", hide(show)), menu(show))
        choose("Szczegóły i odcinki"); started(a)!!.let { assertEquals(DetailActivity::class.java.name, it.component!!.className); assertEquals(show.id, it.getLongExtra("id", 0)) }
        assertEquals(listOf("Oglądaj", "Program TV", "Dodaj do ulubionych", "Program dnia", hide(tv)), menu(tv))
        val live = items().filter { it.kind == Kind.LIVE }.map { it.id }
        menu(tv) { Play.menu(a, it, live) {} }; choose("Oglądaj")
        assertEquals("the remote jumps through the same channels as after an ordinary OK", live, PlayQueue.channels!!.toList()); assertEquals(live.indexOf(tv.id), PlayQueue.index)

        db.saveProgress(film.key, 300_000, 6_000_000); db.markPlayed(film.key)
        assertEquals(listOf("Wznów", "Szczegóły", "Dodaj do ulubionych", "Dodaj do „Do obejrzenia”", "Usuń z ostatnio odtwarzanych", hide(film)), menu(film))
        var gone = 0
        assertEquals("once, and first on its own list", listOf("Usuń z ostatnio odtwarzanych", "Wznów"), menu(film) { i -> Play.menu(a, i, forgotten = { gone++ }) {} }.also { l -> assertEquals(1, l.count { "ostatnio" in it }) }.take(2))
        menu(film); choose("Usuń z ostatnio odtwarzanych"); settle()
        assertEquals(1, changed); assertEquals(0, gone); assertEquals(0L, db.played(film.key)); assertFalse("Usuń z ostatnio odtwarzanych" in menu(film))
    }

    // --- 2 and 6: search ---

    private fun search(): Pair<MainActivity, HitGrid> {
        val a = open(MainActivity::class.java)
        views(a.window.decorView).filterIsInstance<EditText>().first { it.isShown }.setText("gwiezd"); settle(80)
        return a to views(a.window.decorView).filterIsInstance<HitGrid>().single()
    }
    private fun tile(grid: HitGrid, name: String): Tile {
        fun now() = views(grid).filterIsInstance<Tile>().firstOrNull { name in "${it.contentDescription}" }
        repeat(6) { if (now() == null) { grid.scrollBy(0, 400); settle(3) } }
        return now() ?: throw AssertionError("$name: ${views(grid).filterIsInstance<Tile>().map { it.contentDescription }}")
    }
    private fun panel(a: Activity) = views(a.window.decorView).filterIsInstance<Flow>().single()
    private fun inPanel(a: Activity) = panel(a).let { p -> (0 until p.childCount).map { p.getChildAt(it) as Button } }
    private fun fits(a: Activity) {
        val flow = panel(a); val box = flow.parent as ViewGroup
        for (b in inPanel(a)) { assertTrue("${b.text}: ${b.right} of ${flow.width}", b.right <= flow.width && b.bottom <= flow.height); assertEquals("${b.text}", 1, b.lineCount) }
        val plot = box.getChildAt(2) as TextView
        assertTrue("the description stays: ${plot.height}", plot.height >= minOf(4, plot.lineCount) * plot.lineHeight)
        val last = (0 until box.childCount).map(box::getChildAt).last { it.isShown }
        assertTrue("nothing sticks out: ${last.bottom} of ${box.height}", last.bottom <= box.height)
    }

    @Test fun searchPanelHasWhatTheMenuHas() {
        db.saveProgress(one("Gwiezdna noc").key, 300_000, 6_000_000)
        val (a, grid) = search()
        fun look(name: String, shot: String): List<String> { focus(tile(grid, name)); settle(20); fits(a); shot(a, shot); return inPanel(a).map { "${it.text}" } }
        assertEquals(listOf("Oglądaj", "Program TV", "Program dnia", "Dodaj do ulubionych"), look("Gwiezdna Dwojka", "wyszukiwarka-kanal"))
        while (started(a) != null) Unit
        inPanel(a)[1].performClick(); assertEquals(GuideActivity::class.java.name, started(a)!!.component!!.className)
        inPanel(a)[2].performClick(); settle(); assertTrue(text(), "Kabaret" in text()); dialog().dismiss()
        assertEquals(listOf("Wznów", "Szczegóły", "Dodaj do ulubionych", "Dodaj do „Do obejrzenia”"), look("Gwiezdna noc", "wyszukiwarka-film"))
        assertEquals(listOf("Odtwórz", "Szczegóły i odcinki", "Dodaj do ulubionych", "Dodaj do „Do obejrzenia”"), look("Gwiezdna przystan", "wyszukiwarka-serial"))
        // The change shows at once and the selection stays on the button.
        focus(inPanel(a)[3]); inPanel(a)[3].performClick(); settle(20)
        assertEquals("Usuń z „Do obejrzenia”", "${inPanel(a)[3].text}"); assertSame(inPanel(a)[3], focused(a)); assertTrue(one("Gwiezdna przystan").watch)
        assertTrue("the description does not disappear", views(panel(a).parent as View).any { (it as? TextView)?.text.toString().startsWith("Załoga") })
    }

    @Test fun heldOkOnABroadcastOnlyAsks() {
        val (a, grid) = search()
        val t = tile(grid, "W programie TV, Gwiezdny szlak".takeIf { n -> views(grid).any { n in "${it.contentDescription}" } } ?: "Gwiezdny szlak, Gwiezdna Jedynka")
        focus(t); settle(20)
        assertEquals(listOf("Oglądaj", "Program TV", "Obejrzyj z listy"), inPanel(a).map { "${it.text}" }); fits(a); shot(a, "wyszukiwarka-audycja")
        while (started(a) != null) Unit
        t.performLongClick(); settle(20)
        assertNull("nothing plays by itself", started(a)); assertTrue(text(), "Opis filmu z programu." in text())
        assertEquals("Oglądaj", "${dialog().getButton(DialogInterface.BUTTON_POSITIVE).text}"); assertEquals("Obejrzyj z listy", "${dialog().getButton(DialogInterface.BUTTON_NEGATIVE).text}")
        dialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick(); settle(20)
        assertEquals(PlayerActivity::class.java.name, started(a)!!.component!!.className); assertTrue(PlayQueue.isLive)
        t.performClick(); settle(20); assertFalse(dialog().isShowing); assertEquals("an ordinary OK still plays at once", PlayerActivity::class.java.name, started(a)!!.component!!.className)
    }

    @Test fun hiddenCategoryLeavesTheResults() {
        val (a, grid) = search()
        val film = one("Gwiezdna noc"); val t = tile(grid, "Gwiezdna noc"); focus(t); t.performLongClick(); settle()
        choose("Ukryj kategorię „${db.categoryOf(film.id)!!.name}”"); settle(60)
        assertTrue(views(grid).filterIsInstance<Tile>().none { "Gwiezdna noc" in "${it.contentDescription}" }); assertTrue(focused(a) is Tile)
    }

    // --- 3 and 4: details ---

    @Test fun seriesPlaysFromItsDetails() {
        val show = one("Gwiezdna przystan"); val eps = db.episodes(show.id); assertEquals(8, eps.size)
        val a = open(DetailActivity::class.java, show.id); settle(30)
        shot(a, "szczegoly-serialu")
        assertTrue("the selection starts on an episode: ${focused(a)}", focused(a) is Tile)
        assertTrue(button(a, "▶ Odtwórz").isEnabled)
        button(a, "Opis").performClick(); settle(); assertTrue(long in text()); dialog().dismiss()
        val bar = button(a, "Opis").parent as View; assertTrue(button(a, "Opis").right <= bar.width)
        button(a, "▶ Odtwórz").performClick(); settle(); assertEquals(8, PlayQueue.size); assertEquals("S1 O1", PlayQueue.peek(PlayQueue.index)!!.episode); assertTrue(PlayQueue.ask)

        db.saveProgress(eps[2].key, 300_000, 3_000_000); db.markPlayed(eps[2].key)
        val b = open(DetailActivity::class.java, show.id); settle(30); shot(b, "szczegoly-serialu-przerwanego")
        while (started(b) != null) Unit
        button(b, "▶ Wznów S1 O3").performClick(); settle(); assertEquals(2, PlayQueue.index); assertEquals(PlayerActivity::class.java.name, started(b)!!.component!!.className)

        fun hold(n: Int): List<String> { views(b.window.decorView).filterIsInstance<Tile>().first { (it.tag as? Episode)?.key == eps[n].key }.performLongClick(); settle(); return names() }
        assertEquals("no description, because the lists do not keep one", listOf("Odtwórz"), hold(0))
        assertEquals(listOf("Wznów", "Od początku"), hold(2)); choose("Od początku"); assertTrue(PlayQueue.restart); assertFalse(PlayQueue.ask); assertEquals(2, PlayQueue.index)
        hold(2); choose("Wznów"); assertFalse(PlayQueue.restart); assertFalse(PlayQueue.ask)
    }

    @Test fun descriptionButtonOnlyWhenTheTextIsCut() {
        val film = one("Gwiezdna noc"); val a = open(DetailActivity::class.java, film.id); settle(20)
        fun shown() = views(a.window.decorView).any { it is Button && it.isShown && "${it.text}" == "Opis" }
        val plot = views(a.window.decorView).filterIsInstance<TextView>().first { "${it.text}" == long }
        assertEquals(7, plot.maxLines); assertEquals(plot.layout.getEllipsisCount(plot.lineCount - 1) > 0, shown())
        plot.text = long + long; settle(); assertTrue(shown()); shot(a, "szczegoly-filmu")
        plot.text = "Krótki opis."; settle(); assertFalse(shown())
    }

    // --- 5: the TV guide ---

    private fun key(v: View, action: Int) = v.dispatchKeyEvent(KeyEvent(0, 0, action, KeyEvent.KEYCODE_DPAD_CENTER, 0))
    private fun hold(v: View) { key(v, KeyEvent.ACTION_DOWN); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(700)); key(v, KeyEvent.ACTION_UP); settle() }

    @Test fun guideHasTheChannelMenu() {
        val tv = one("Jedynka"); val a = open(GuideActivity::class.java, tv.id); val v = views(a.window.decorView).filterIsInstance<GuideView>().single()
        assertEquals(tv.id, v.ids[v.row]); button(a, "Kategoria: wszystkie")
        app.guide.day(tv.key)[1].let { app.reminders.add(tv.key, tv.name, it.title, it.start, it.end) }; v.invalidate()
        hold(v); shot(a, "program-tv")
        assertEquals(listOf("Zmień kategorię kanałów", "Opis audycji", "Oglądaj", "Dodaj do ulubionych", "Program dnia"), names().take(5)); assertFalse("Program TV" in names())
        choose("Opis audycji"); assertTrue("Opis filmu z programu." in text()); assertEquals("Oglądaj", "${dialog().getButton(DialogInterface.BUTTON_POSITIVE).text}"); dialog().dismiss()
        hold(v); choose("Dodaj do ulubionych"); assertTrue(one("Jedynka").fav); assertEquals("the selection stays", tv.id, v.ids[v.row])

        v.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT)); settle()
        while (started(a) != null) Unit
        key(v, KeyEvent.ACTION_DOWN); key(v, KeyEvent.ACTION_UP); settle()
        assertTrue(text(), "Opis wieści." in text()); assertEquals("Włącz kanał teraz", "${dialog().getButton(DialogInterface.BUTTON_NEGATIVE).text}")
        dialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick(); settle()
        assertEquals(PlayerActivity::class.java.name, started(a)!!.component!!.className); assertEquals(v.ids.toList(), PlayQueue.channels!!.toList())

        // The list of favourites: a removed channel gives its place to the neighbour, and an empty list leads to the categories.
        db.setFavourite(one("Dwojka").key, true)
        hold(v); choose("Zmień kategorię kanałów"); choose("Ulubione"); settle(20); assertEquals(2, v.ids.size); button(a, "Kategoria: ulubione")
        for (left in 1 downTo 0) { hold(v); choose("Usuń z ulubionych"); settle(20); assertEquals(left, v.ids.size) }
        assertEquals("Kategoria: ulubione", "${(focused(a) as Button).text}")
        v.hold(null, null); settle(); assertEquals("Wszystkie", names()[0])
    }

    @Test fun programmeOfTheDayTurnsTheChannelOn() {
        val a = open(Activity::class.java); val tv = one("Jedynka"); val live = items().filter { it.kind == Kind.LIVE }.map { it.id }
        Play.schedule(a, tv, live); settle(); shadowOf(dialog()).clickOnItem(1); settle()
        assertTrue(text(), "Opis wieści." in text() && tv.name in text()); dialog().getButton(DialogInterface.BUTTON_NEGATIVE).performClick(); settle()
        assertEquals(live, PlayQueue.channels!!.toList()); assertEquals(live.indexOf(tv.id), PlayQueue.index)
        assertNull("not a title from a list", Play.owned(app, app.guide.search("wieczorne", all).single().also { assertEquals(Airings.OTHER, it.kind) }))
    }

    // --- 8: the player ---

    @Test fun favouritesWhileWatching() {
        val show = one("Gwiezdna przystan"); val eps = db.episodes(show.id)
        db.saveProgress(eps[2].key, 300_000, 3_000_000)
        PlayQueue.vod(Play.queue(show, eps), 2, ask = false, restart = true)
        val a = open(PlayerActivity::class.java)
        assertFalse("from the beginning only once", PlayQueue.restart); assertEquals(0L, PlayerActivity::class.java.getDeclaredField("startAt").apply { isAccessible = true }.get(a))
        a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_INFO)); settle(20); shot(a, "odtwarzacz-serial")
        button(a, "☆ Do ulubionych").performClick(); settle(); assertTrue("an episode means its series", one("Gwiezdna przystan").fav); button(a, "★ W ulubionych").performClick(); settle(); assertFalse(one("Gwiezdna przystan").fav)
        a.finish(); shadowOf(Looper.getMainLooper()).idle()

        val film = one("Gwiezdna noc"); db.setFavourite(film.key, true)
        PlayQueue.vod(listOf(PlayQueue.of(app, film)!!), 0, ask = false)
        val b = open(PlayerActivity::class.java); b.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_INFO)); settle(20); shot(b, "odtwarzacz-film")
        button(b, "★ W ulubionych").performClick(); settle(); assertFalse(one("Gwiezdna noc").fav)
    }

    /** The longest usual names of everything at once. */
    @Test fun playerButtonsFit() {
        val a = open(Activity::class.java); val ui = PlayerUi(a, false); a.setContentView(ui); val no = {}
        ui.buttons(listOf("−10 s" to no, "Odtwórz" to no, "+30 s" to no, "Od początku" to no, "Następny odcinek" to no, "★ W ulubionych" to no),
            listOf("Dźwięk: angielski" to no, "Napisy: angielski" to no, "Wersja: Dom · PL · FHD" to no), 1)
        ui.show(PlayerUi.Mode.FULL); settle(); shot(a, "odtwarzacz-najdluzsze-napisy")
        assertTrue(views(ui).any { it is Button && "${it.text}" == "★ Ulubione" && "${it.contentDescription}" == "W ulubionych" })
        val l = views(ui).filterIsInstance<Button>(); val bar = l[0].parent as View
        for (b in l) assertTrue("${b.text}: ${b.left}-${b.right} of ${bar.width}, needs ${b.paint.measureText("${b.text}")}", b.right <= bar.width && b.width - b.paddingLeft - b.paddingRight >= b.paint.measureText("${b.text}").toInt())
    }

    private companion object { const val A = "https://epg.example/a" }
}
