package pl.szybkatv

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as Setup
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Tags
import pl.szybkatv.data.*
import pl.szybkatv.ui.*
import java.io.File

/** Several accounts: marks on tiles, switching one off, language marks only, and carrying the settings to another device. */
@RunWith(RobolectricTestRunner::class)
@Setup(sdk = [34], application = App::class, qualifiers = "pl-w960dp-h540dp-land-xhdpi")
class AccountsTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val db get() = app.db
    private fun settle(n: Int = 12) = repeat(n) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idle() }
    private fun q(kind: Int = Query.ANY, cat: Long = Query.ALL, regions: Set<String> = emptySet()) = Query(kind, cat, regions, 0, 0, false)
    private fun names(q: Query) = db.itemsInOrder(db.ids(q).toList()).map { it.name }

    private fun account(name: String, vararg e: Pair<String, String>): Long {
        val f = "$name.m3u"
        File(Source.dir(app).apply { mkdirs() }, f).writeText("#EXTM3U\n" + e.withIndex().joinToString("") { (n, x) -> "#EXTINF:-1 group-title=\"${x.first}\",${x.second}\nhttp://$name/${if (x.first.startsWith("Film")) "movie/$n.mp4" else "$n.ts"}\n" })
        val id = db.addSource(name, false, "file:$f", "", "", "")
        Importer(app, db) {}.run(db.source(id)!!)
        return id
    }
    private var a = 0L; private var b = 0L
    private fun two() {
        a = account("Pierwsze", "Filmy PL" to "PL | Wspolny (2020) FHD", "Filmy PL" to "PL | Tylko A (2019)", "Kanaly A" to "PL | TVN HD")
        b = account("Drugie", "Filmy B" to "PL | Wspolny (2020) HD", "Filmy B" to "PL | Tylko B (2018)", "Kanaly B" to "PL | TVN FHD", "Filmy X" to "Bez Jezyka (2017)", "Filmy X" to "DE | Fremd (2016)")
        assertEquals("wspólny film to jedna para wersji", 2, db.versions(db.ids(q(Kind.MOVIE)).first()).size)
    }
    private fun off(id: Long, on: Boolean) { app.settings.setPaused(id, on); app.changed(); settle(3) }

    @Test fun marks() {
        assertEquals("AZJA", Tags.default("Azja")); assertEquals("KONT1", Tags.default("Konto 1")); assertEquals(5, Tags.length("ŁÓŻKO"))
        assertEquals(2, Tags.of(listOf(Triple(1L, "Konto testowe", ""), Triple(2L, "Konto testy", ""))).values.toSet().size)
        two(); app.changed(); settle()
        val i = db.item(db.ids(q(Kind.MOVIE)).first())!!
        assertEquals(app.tags[i.source], app.tag(i)); assertEquals(2, app.tags.size)
        off(b, true); assertTrue("jedno konto nie potrzebuje znaczka", app.tags.isEmpty())
    }

    @Test fun switchedOffAccountDisappearsEverywhereAndComesBack() {
        two()
        val shared = db.versions(db.ids(q(Kind.MOVIE)).first()); val (first, second) = shared.map { db.item(it)!! }
        assertEquals("lepsza wersja jest z pierwszego", a, first.source)
        val onlyA = db.items(db.ids(q(Kind.MOVIE)).toList()).first { it.name.startsWith("Tylko A") }
        for (i in listOf(first, onlyA)) { db.setFavourite(i.key, true); db.setWatch(i.key, true); db.markPlayed(i.key); db.saveProgress(i.key, 60_000, 600_000) }
        fun all() = listOf(q(), q(cat = Query.RECENT), q(cat = Query.FAVOURITES), q(cat = Query.WATCH), q(Kind.LIVE)).map { names(it) } + listOf(db.categories(q()).map { "${it.name} ${it.count}" }, db.allCategories(Kind.MOVIE).map { it.first.name })
        val before = all()
        app.finder.prepare(1); fun found(t: String) = app.finder.find(t, q()).map { db.item(it.id)!!.source }
        assertTrue(a in found("tylko a"))

        off(a, true)
        for (l in all()) assertFalse("$l", l.any { "Tylko A" in it || "Filmy PL" in it || "Kanaly A" in it })
        for (c in listOf(Query.RECENT, Query.FAVOURITES, Query.WATCH)) {
            val l = db.itemsInOrder(db.ids(q(cat = c)).toList()); assertEquals("widać wersję z drugiego konta", listOf(second.id), l.map { it.id })
            assertEquals("wspólny postęp", 60_000L, l[0].pos); assertTrue(l[0].fav)
        }
        assertEquals(listOf(second.id), db.versions(second.id).toList()); assertEquals(second.id, db.continued(second.id))
        assertEquals("kafelek z launchera", listOf(second.id), db.awake(longArrayOf(first.id, onlyA.id)).toList())
        assertTrue(a !in found("tylko a") && a !in found("wspolny") && b in found("wspolny"))
        assertFalse(db.unwatched(Kind.MOVIE, q()).any { db.item(it)!!.source == a }); assertFalse(db.addedIds(q(), 30, 20).any { db.item(it)!!.source == a })
        assertEquals("obejrzane na wyłączonym koncie nie wraca jako nowe", false, second.id in db.unwatched(Kind.MOVIE, q()))
        assertEquals(1, db.idOf(db.itemsInOrder(db.ids(q(Kind.LIVE)).toList()).single().key, Kind.LIVE, q())?.let { 1 })
        off(b, true); assertTrue(db.ids(q()).isEmpty() && db.categories(q()).isEmpty() && db.ids(q(cat = Query.RECENT)).isEmpty())
        off(b, false); off(a, false)
        assertEquals("wszystko wraca", before, all())
    }

    @Test fun seriesGoesOnWhereAnotherAccountStopped() {
        fun e(n: Int) = Episode(1, n, "", "", "9:e:$n", "", "", 0, 0, false)
        val d = Details("", "", (1..4).map(::e))
        fun show(at: String, pos: Long, dur: Long) = Item(1, 9, Kind.SERIES, "S", "", 0, 0, 0f, "", "1", "", "9:2:1", "", "", false, pos, dur, 0, false, at, emptyList(), 0)
        assertEquals(3, Play.next(Play.carried(show("S1 O3", 60_000, 600_000), d).episodes)!!.number)
        assertEquals("obejrzany prowadzi do następnego", 4, Play.next(Play.carried(show("S1 O3", 599_000, 600_000), d).episodes)!!.number)
        assertEquals(1, Play.next(Play.carried(show("", 0, 0), d).episodes)?.number ?: 1)
    }

    @Test fun onlyChosenLanguage() {
        two(); val pl = setOf("PL")
        assertTrue(names(q(Kind.MOVIE, regions = pl)).any { it.startsWith("Bez") })
        app.settings.setStrict(b, true); app.settings.regions = pl
        assertFalse(names(q(Kind.MOVIE, regions = pl)).any { it.startsWith("Bez") || it.startsWith("Fremd") }); assertTrue(names(q(Kind.MOVIE, regions = pl)).any { it.startsWith("Tylko B") })
        app.finder.prepare(1); assertTrue(app.finder.find("jezyka", q(regions = pl)).isEmpty())
        assertTrue("bez wybranego języka nic nie znika", names(q(Kind.MOVIE)).any { it.startsWith("Bez") })
    }

    // ---------- Configuration ----------

    private val lists = arrayOf("Filmy PL" to "PL | Raz (2020)", "Filmy DE" to "DE | Zwei (2019)", "Kanaly" to "PL | TVN HD", "Sport" to "PL | Sport 1")
    private fun hide(vararg names: String) = db.setHidden(db.allCategories(Kind.MOVIE).plus(db.allCategories(Kind.LIVE)).map { it.first }.filter { it.name in names }.map { it.id }, true)
    private fun visible() = db.categories(q()).map { it.name }

    @Test fun configurationMovesToAnotherDevice() {
        val x = db.addSource("Tajna nazwa", true, "http://tajny.serwer.example:80", "tajny-login", "tajne-haslo", "tajny-agent"); app.settings.setTag(x, "TAJNY")
        db.writableDatabase.execSQL("INSERT INTO hidden VALUES($x,1,'Dla tajny-login')")
        account("Lista", *lists); hide("Filmy DE", "Sport")
        val s = app.settings
        s.tmdbToken = "tajny-klucz"; s.guideUrl = "http://tajny-epg.example/x?user=tajny-login"; s.regions = setOf("PL"); s.minQuality = 2; s.autoNext = false; s.subtitleSize = 2; s.listEvery = 12; s.rowLimit = 25; s.wikidata = false
        RowEdit.save(app, Query.ANY, listOf("fav", "0:Kanaly", "1:Filmy PL"), false); s.setRowPins(Kind.MOVIE, listOf("1:Filmy PL")); s.setRowOff(Query.ANY, "today", true)
        db.setFavourite("ulubione-tajny", true)
        val text = Config.text(app)
        for (t in listOf("tajn", "example", "http", "Pierwsze", "Lista", "\"source\"")) assertFalse(t, text.contains(t, ignoreCase = true) && t != "Lista" || t == "Lista" && "\"Lista\"" in text)
        val own = s.rowOwn(Query.ANY); val shown = visible(); assertEquals(setOf("Filmy PL", "Kanaly"), shown.toSet())

        // Another device: other account numbers, nothing hidden, default settings.
        for (o in db.sources()) { db.deleteSource(o.id); s.forgetSource(o.id) }
        app.getSharedPreferences("settings", 0).edit().clear().commit()
        account("Obca", "Cos innego" to "PL | A", "Jeszcze" to "PL | B"); val to = account("Nowa", *lists, "Filmy nowe" to "PL | Nowy (2021)")
        val c = Config.parse(text); val targets = c.match(app)
        assertEquals(listOf(null, to), targets)
        assertTrue(c.summary(app, targets).let { "język treści" in it && "Nowa: ukryte kategorie: 2 (teraz 0)" in it })
        c.apply(app, targets)
        assertEquals(shown.toSet() + setOf("Filmy nowe", "Cos innego", "Jeszcze"), visible().toSet())
        assertEquals(listOf<Any?>(setOf("PL"), 2, false, 2, 12, 25, false, own, listOf("1:Filmy PL"), listOf("today")), listOf(s.regions, s.minQuality, s.autoNext, s.subtitleSize, s.listEvery, s.rowLimit, s.wikidata, s.rowOwn(Query.ANY), s.rowPins(Kind.MOVIE), s.rowsOff(Query.ANY)))
        assertEquals("", c.summary(app, targets))
        Config.undo(app)
        assertTrue("Filmy DE" in visible() && "Sport" in visible()); assertEquals(emptySet<String>(), s.regions); assertTrue(s.autoNext); assertNull(s.rowOwn(Query.ANY)); assertFalse(Config.canUndo(app))
    }

    @Test fun categoriesNotThereYetHideAfterRefresh() {
        account("Lista", *lists); hide("Filmy DE"); val text = Config.text(app)
        for (o in db.sources()) db.deleteSource(o.id)
        val id = db.addSource("Pusta", false, "file:Lista.m3u", "", "", "")
        val c = Config.parse(text); assertEquals("bez listy nie zgaduje", listOf<Long?>(null), c.match(app))
        c.apply(app, listOf(id)); Importer(app, db) {}.run(db.source(id)!!)
        assertFalse("Filmy DE" in visible()); assertTrue("Sport" in visible())
    }

    @Test fun badFilesChangeNothing() {
        account("Lista", *lists); val good = Config.text(app); val before = Config.text(app, copy = true)
        val bad = listOf("", "abc", "{}", "[]", good.dropLast(20), good.replace("\"szybka-tv\"", "\"inna\""), good.replace("\"format\": 1", "\"format\": 2"), good.replace("\"format\": 1", "\"format\": \"1\""),
            good.replace("\"quality\": 0", "\"quality\": 99"), good.replace("\"quality\": 0", "\"quality\": true"), good.replace("\"adult\": false", "\"adult\": \"tak\""), good.replace("\"lists\": [", "\"lists\": [7,"),
            "[".repeat(100_000))
        for (t in bad) { assertNotEquals(good, t); assertThrows(t.take(40), Config.Bad::class.java) { Config.parse(t) } }
        Config.parse(good.replaceFirst("{", "{\"nieznane\":{\"a\":[1]},"))
        assertEquals(before, Config.text(app, copy = true))
        // A failed write takes everything back.
        val c = Config.parse(good.replace("\"quality\": 0", "\"quality\": 3")); hide("Sport"); val kept = Config.text(app, copy = true)
        db.writableDatabase.execSQL("CREATE TRIGGER t BEFORE DELETE ON hidden BEGIN SELECT RAISE(ABORT,'x'); END")
        assertThrows(Exception::class.java) { c.apply(app, c.match(app)) }
        db.writableDatabase.execSQL("DROP TRIGGER t"); assertEquals(kept, Config.text(app, copy = true))
    }

    @Test fun twoThousandCategories() {
        val many = Array(2500) { "Grupa numer $it" to "PL | Kanal $it" }
        val id = account("Duza", *many)
        db.setHidden(db.allCategories(Kind.LIVE).map { it.first.id }.take(2000), true); val text = Config.text(app); println("plik ${text.length} znaków")
        app.db.unhideAll(); val t = System.nanoTime(); val c = Config.parse(text); c.apply(app, c.match(app)); println("wczytanie ${(System.nanoTime() - t) / 1_000_000} ms")
        assertEquals(500, db.categories(q()).size); assertEquals(2000, db.hiddenKeys(id).size)
    }

    // ---------- Home screen ----------

    private fun texts(v: View): List<String> = if (!v.isShown) emptyList() else if (v is ViewGroup) (0 until v.childCount).flatMap { texts(v.getChildAt(it)) } else listOf((v as? TextView)?.text?.toString().orEmpty())
    private fun bar(v: View): TopBar? = v as? TopBar ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { bar(g.getChildAt(it)) } }
    private fun judge(h: Health?) { App::class.java.getDeclaredMethod("judge", Health::class.java).apply { isAccessible = true }.invoke(app, h); app.onLink?.invoke() }
    private fun home() = Robolectric.buildActivity(MainActivity::class.java).also { androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false) }.setup().get().also { settle() }

    @Test fun accountDotOnlyWithAConfirmedProblem() {
        two(); val m = home(); val bar = bar(m.window.decorView)!!
        assertFalse("nic złego, nie ma wskaźnika", bar.iptv.isShown)
        val bad = Health(false, "Serwer nie odpowiada")
        judge(bad); assertFalse("pierwsza porażka czeka na potwierdzenie", bar.iptv.isShown)
        judge(bad); assertTrue(bar.iptv.isShown); assertTrue("IPTV: serwer nie odpowiada" in texts(bar))
        assertTrue(bar.iptv.requestFocus()); judge(Health(true, "Działa")); assertFalse(bar.iptv.isShown); assertTrue("fokus nie ginie", bar.types.selected.isFocused)
        judge(Health(true, "Drugie: Konto wygasło", partial = true)); judge(Health(true, "Drugie: Konto wygasło", partial = true)); assertTrue("IPTV: Drugie, konto wygasło" in texts(bar))
        judge(null); assertFalse("bez Surfsharka wystarczy jego wskaźnik", bar.iptv.isShown)
        val gear = bar.getChildAt(bar.childCount - 1)
        assertSame(bar.menu, bar.focusSearch(gear, View.FOCUS_RIGHT)); assertSame(gear, bar.focusSearch(bar.menu, View.FOCUS_LEFT)); assertSame(bar.menu, bar.focusSearch(bar.search, View.FOCUS_LEFT))
    }

    @Test fun ownStreamThatHasJustClosedIsNotABusyAccount() {
        two(); val m = home(); val bar = bar(m.window.decorView)!!; val player = Any()
        val busy = Health(true, "Drugie: Konto zajęte (1 z 1)", partial = true, busy = true); val dead = Health(false, "Serwer nie odpowiada")
        app.setPlaying(player, true); app.setPlaying(player, false)
        repeat(3) { judge(busy) }; assertFalse("to nasze własne połączenie", bar.iptv.isShown)
        judge(dead); judge(dead); assertTrue("prawdziwa awaria nie czeka", bar.iptv.isShown)
        judge(busy); assertFalse(bar.iptv.isShown)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofMinutes(3))
        judge(busy); judge(busy); assertTrue("ktoś inny naprawdę zajmuje konto", bar.iptv.isShown)
    }

    @Test fun pinAndNoAccountsOnHome() {
        two(); app.settings.type = Query.ANY
        val m = home(); fun titles() = all(m.window.decorView).filterIsInstance<TextView>().filter { it.compoundDrawablesRelative[2] != null }.map { it.text.toString().substringBefore(" (") }
        assertTrue(titles().isEmpty())
        val key = db.categories(q()).first().let { "${it.kind}:${it.raw}" }; val name = db.categories(q()).first().name
        RowEdit.pin(app, Query.ANY, key); val m2 = home(); assertEquals(listOf(name), all(m2.window.decorView).filterIsInstance<TextView>().filter { it.compoundDrawablesRelative[2] != null }.map { it.text.toString().substringBefore(" (") })
        off(a, true); off(b, true)
        val none = home(); assertTrue(texts(none.window.decorView).let { l -> l.any { "Wszystkie konta są wyłączone" in it } && "Otwórz ustawienia" in l })
    }
    private fun all(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { all(v.getChildAt(it)) } else emptyList()
}
