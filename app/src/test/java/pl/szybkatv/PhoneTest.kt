package pl.szybkatv

import android.app.AlertDialog
import android.content.DialogInterface
import android.os.Looper
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLog
import pl.szybkatv.data.*
import pl.szybkatv.ui.*
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URLEncoder
import java.util.concurrent.FutureTask
import kotlin.concurrent.thread

/** Settings from the phone: who gets in, what they see, and what does not happen without OK on the TV. Real sockets on the loopback address. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "pl-w960dp-h540dp-land-xhdpi")
class PhoneTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private lateinit var c: ActivityController<PhoneActivity>
    private lateinit var a: PhoneActivity
    private val server get() = a.server!!
    private var cookie = ""
    private val secrets = listOf("tajny.serwer.example", "tajny-login", "tajne-haslo", "eyJabc.eyJdef.tajny_klucz", "tajny-agent")
    private var replies: (String) -> String = { """{"user_info":{"auth":"1","status":"Active"}}""" }

    private fun settle(n: Int = 8) = repeat(n) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idle() }

    @Before fun start() {
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { x -> Response.Builder().request(x.request()).protocol(Protocol.HTTP_1_1).code(200).message("x").body(replies(x.request().url.toString()).toResponseBody("text/plain".toMediaType())).build() }).build()
        Net.client = { client }; Net.halted = false
        Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, Vpn.State.CONFIRMED)
        app.db.addSource("Moje", true, "http://tajny.serwer.example:8080", "tajny-login", "tajne-haslo", "tajny-agent")
        app.settings.tmdbToken = secrets[3]
        app.settings.guideUrl = "https://epg.example/x.gz?user=tajny-login"
        c = Robolectric.buildActivity(PhoneActivity::class.java); a = c.get(); a.home = { HomeNet(InetAddress.getByName("127.0.0.1"), 32) }
        c.setup(); settle()
    }
    @After fun stop() { a.server?.stop() }

    private class Answer(val code: Int, val head: String, val body: String) { fun header(n: String) = Regex("(?im)^$n: (.*?)\r?$").find(head)?.groupValues?.get(1).orEmpty() }

    /** Sends a raw request and runs the main thread in the meantime. */
    private fun raw(text: String, from: String = "127.0.0.1", port: Int = server.port): Answer? {
        val f = FutureTask { Socket().use { s ->
            s.bind(InetSocketAddress(from, 0)); s.connect(InetSocketAddress("127.0.0.1", port), 2000); s.soTimeout = 6000
            try { s.getOutputStream().write(text.toByteArray()); s.getOutputStream().flush(); s.getInputStream().readBytes().toString(Charsets.UTF_8) } catch (e: java.io.IOException) { "" }
        } }
        thread { f.run() }
        while (!f.isDone) settle(1)
        val t = f.get().ifEmpty { return null }
        return Answer(t.substring(9, 12).toInt(), t.substringBefore("\r\n\r\n"), t.substringAfter("\r\n\r\n"))
    }
    private fun host() = "127.0.0.1:${server.port}"
    private fun get(path: String, jar: String = cookie, host: String = host()) = raw("GET $path HTTP/1.1\r\nHost: $host\r\nCookie: s=$jar\r\n\r\n")!!
    private fun post(path: String, vararg f: Pair<String, String>, jar: String = cookie, origin: String = "http://${host()}"): Answer {
        val b = f.joinToString("&") { "${it.first}=${URLEncoder.encode(it.second, "UTF-8")}" }
        return raw("POST $path HTTP/1.1\r\nHost: ${host()}\r\nOrigin: $origin\r\nCookie: s=$jar\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: ${b.length}\r\n\r\n$b")!!
    }
    private fun join() { val r = post("/join", "k" to server.link.substringAfterLast('/')); assertEquals(303, r.code); assertTrue("HttpOnly; SameSite=Strict" in r.header("Set-Cookie")); cookie = r.header("Set-Cookie").substringAfter("s=").substringBefore(';') }
    private fun token() = Regex("name=t value=\"(\\w+)\"").find(get("/?s=3").body)!!.groupValues[1]
    private fun set(id: String, v: String, vararg more: Pair<String, String>) = post("/set", "t" to token(), "id" to id, "v" to v, "b" to "/?s=0", *more).also { settle() }
    private fun texts(v: android.view.View): List<String> = if (v is android.view.ViewGroup) (0 until v.childCount).flatMap { texts(v.getChildAt(it)) } else listOf((v as? android.widget.TextView)?.text?.toString().orEmpty())
    private fun screen() = texts(a.window.decorView).joinToString("\n")
    private fun answer(yes: Boolean) { (ShadowDialog.getLatestDialog() as AlertDialog).getButton(if (yes) DialogInterface.BUTTON_POSITIVE else DialogInterface.BUTTON_NEGATIVE).performClick(); settle(15) }

    // ---------- Entering ----------

    @Test fun onlyTheRightCodeAndOnlyOnce() {
        val link = server.link.substringAfterLast('/'); val digits = server.code
        assertTrue(link.length >= 32); assertEquals(6, digits.length); assertTrue(digits.chunked(3).joinToString(" ") in screen()); assertTrue("Czekam na telefon" in screen())
        assertTrue("bez wejścia widać tylko pytanie o kod", "name=code" in get("/?s=0").body); assertEquals(403, post("/set", "id" to "adult", "v" to "1").code)
        assertEquals("samo otwarcie linku jeszcze niczego nie zużywa", 200, get("/p/$link").code); assertFalse(server.joined)
        assertEquals(403, post("/join", "code" to if (digits == "000000") "000001" else "000000").code)
        val r = post("/join", "code" to digits); assertEquals(303, r.code); assertTrue(server.joined); assertEquals("", server.code)
        assertEquals("zużyty kod", 403, post("/join", "code" to digits).code); assertEquals("zużyty kod QR", 403, post("/join", "k" to link).code)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2)); assertTrue("Telefon połączony" in screen()); assertFalse(digits.chunked(3).joinToString(" ") in screen())
        assertTrue("drugi telefon czeka", "Inny telefon" in get("/", jar = "obcy").body)
    }

    @Test fun fiveWrongCodesGiveANewOne() {
        val old = server.code; val link = server.link
        repeat(5) { assertEquals(403, post("/join", "code" to "12").code) }
        assertNotEquals(link, server.link); assertEquals(403, post("/join", "k" to link.substringAfterLast('/')).code)
        if (old != server.code) assertEquals(403, post("/join", "code" to old).code)
        var n = 0; while (!server.stopped && n++ < 30) post("/join", "code" to "1")
        assertTrue("zgadywać bez końca nie wolno", server.stopped)
    }

    @Test fun strangersAreRefused() {
        assertNull("spoza sieci domowej", raw("GET / HTTP/1.1\r\nHost: ${host()}\r\n\r\n", from = "127.0.0.2"))
        join(); val t = token()
        assertEquals("obca nazwa serwera", 421, get("/", host = "zly.example:${server.port}").code)
        assertEquals("obca strona", 403, post("/set", "t" to t, "id" to "adult", "v" to "1", origin = "http://zly.example").code)
        assertEquals("obca sesja", 403, post("/set", "t" to t, "id" to "adult", "v" to "1", jar = "abc").code)
        assertEquals("brak tokenu", 403, post("/set", "id" to "adult", "v" to "1").code)
        assertEquals("zły token", 403, post("/set", "t" to "abc", "id" to "adult", "v" to "1").code)
        settle(); assertFalse(app.settings.adult)
        assertEquals(405, raw("DELETE / HTTP/1.1\r\nHost: ${host()}\r\n\r\n")!!.code)
        assertEquals("za duże", 413, raw("POST /set HTTP/1.1\r\nHost: ${host()}\r\nOrigin: http://${host()}\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: 999999\r\n\r\n")!!.code)
        assertEquals("za długi nagłówek", 431, raw("GET / HTTP/1.1\r\nHost: ${host()}\r\nX: ${"a".repeat(9000)}\r\n\r\n")!!.code)
        val h = get("/"); assertEquals("no-store", h.header("Cache-Control")); assertEquals("same-origin", h.header("Referrer-Policy")); assertTrue("default-src 'none'" in h.header("Content-Security-Policy"))
        assertFalse("nic z zewnątrz", Regex("(src|href|action)=\"?(https?:)?//").containsMatchIn(h.body)); assertFalse("<script>" in h.body || "onclick" in h.body || "<style" in h.body || " style=" in h.body)
    }

    @Test fun serverLivesOnlyWithTheScreen() {
        val port = server.port; val s = server
        c.pause(); settle(); assertTrue(s.stopped); assertNull(a.server)
        assertThrows(java.util.concurrent.ExecutionException::class.java) { raw("GET / HTTP/1.1\r\n\r\n", port = port) }
        c.resume(); settle(); assertFalse(server.stopped)
        var time = 0L
        val old = PhoneServer(HomeNet(InetAddress.getByName("127.0.0.1"), 8), PhonePage(app, a)) { time }
        time = PhoneServer.IDLE - 1; old.tick(); assertFalse(old.stopped); time++; old.tick(); assertTrue(old.stopped)
    }

    @Test fun homeNetworkOnly() {
        val n = HomeNet(InetAddress.getByName("192.168.5.111"), 24)
        assertTrue(n.has(InetAddress.getByName("192.168.5.7"))); for (x in listOf("192.168.2.7", "10.20.0.2", "8.8.8.8", "::1")) assertFalse(x, n.has(InetAddress.getByName(x)))
        for (x in listOf("wlan0", "eth0")) assertTrue(HomeNet.usable(x, false, false)); for (x in listOf("tun0", "ppp0", "wg0", "rmnet0", "lo")) assertFalse(x, HomeNet.usable(x, false, false)); assertFalse(HomeNet.usable("wlan0", false, true))
    }

    // ---------- Content ----------

    private fun everyPage() = Options.SECTIONS.indices.map { "/?s=$it" } + listOf("/config", "/errors?a=-1", "/errors?a=1", "/account?id=0", "/account?id=1", "/rows?type=-1", "/rows?type=1", "/categories?kind=0")

    @Test fun everySettingIsOnThePageAndNoSecret() {
        join()
        val o = Options(app).apply { facts = read() }
        for (n in Options.SECTIONS.indices) {
            val page = get("/?s=$n").body
            for (x in o.section(n)) if (x.tvOnly) assertFalse(x.name, ">${x.name}<" in page) else assertTrue("${Options.SECTIONS[n]}: brak „${x.name}”", PhonePage.esc(x.name) in page)
        }
        val settings = o.section(3) + o.section(4) + o.section(Options.SECTIONS.size - 1); assertTrue(settings.count { it.type == Option.Type.SWITCH } >= 6)
        for (p in everyPage()) { val r = get(p); assertEquals(p, 200, r.code); for (s in secrets) assertFalse("$p: ${s.take(8)}", s in r.body); assertFalse(p, Regex("(?i)m3u|xtream|get\\.php").containsMatchIn(r.body)) }
        assertFalse("epg.example" in get("/?s=1").body)
        assertFalse(ShadowLog.getLogs().any { l -> secrets.any { it in l.msg.orEmpty() || it in l.throwable?.stackTraceToString().orEmpty() } })
        assertFalse(secrets.any { it in screen() })
    }

    @Test fun savingWorksAtOnce() {
        join()
        set("adult", "1"); assertTrue(app.settings.adult); assertTrue("Treści dla dorosłych: widoczne" in screen()); assertTrue("checked" in get("/?s=4").body.substringAfter("Treści dla dorosłych").substringBefore("</form>"))
        set("adult", ""); assertFalse(app.settings.adult)
        set("quality", "2"); assertEquals(2, app.settings.minQuality); set("quality", "77"); assertEquals(2, app.settings.minQuality)
        set("listEvery", "6"); set("subtitleSize", "2"); set("autoNext", "0"); set("askResume", "0"); set("autoUpdate", "0"); set("wikidata", "0"); set("rowLimit", "25"); set("rowMode", "1")
        val s = app.settings; assertEquals(listOf<Any>(6, 2, false, false, false, false, 25, 1), listOf(s.listEvery, s.subtitleSize, s.autoNext, s.askResume, s.autoUpdate, s.wikidata, s.rowLimit, s.rowMode(s.type)))
        set("guide", "ftp://x"); assertTrue("tajny-login" in s.guideUrl); set("guide", "https://inny.example/p.gz"); assertEquals("https://inny.example/p.gz", s.guideUrl)
        set("guide", ""); assertEquals("puste pole niczego nie kasuje", "https://inny.example/p.gz", s.guideUrl); set("guide", "", "clear" to "1"); assertEquals("", s.guideUrl)
        for (bad in listOf("vpn", "password:1", "account:1", "", "nie-ma")) set(bad, "1")
        post("/rows", "t" to token(), "type" to "-1", "key" to "fav", "do" to "top", "b" to "/rows?type=-1"); settle(); assertEquals("fav", RowEdit.list(app, Query.ANY).first().key)
        post("/rows", "t" to token(), "type" to "-1", "key" to "recent", "do" to "hide"); settle(); assertTrue("recent" in s.rowsOff(Query.ANY))
        post("/rows", "t" to token(), "type" to "-1", "do" to "reset"); settle(); assertTrue(s.rowsOff(Query.ANY).isEmpty())
        // A bad return address does not lead the phone to a foreign page.
        assertEquals("/", set("adult", "", "x" to "y").let { post("/set", "t" to token(), "id" to "adult", "b" to "//zly.example").header("Location") })
    }

    @Test fun dangerousThingsNeedOkOnTheTv() {
        join()
        set("remove:1", ""); assertEquals(1, app.db.sources().size); assertTrue("Potwierdź na telewizorze" in get("/?s=0").body)
        set("clear", ""); assertTrue("drugie pytanie czeka", "Najpierw odpowiedz" in get("/?s=0").body || "Potwierdź" in get("/?s=0").body)
        answer(false); assertEquals(1, app.db.sources().size); assertTrue("Anulowane" in get("/?s=0").body)
        val t = token()
        post("/account", "t" to t, "id" to "1", "name" to "", "url" to "", "user" to "", "pass" to "nowe-haslo", "agent" to ""); settle()
        assertEquals("tajne-haslo", app.db.source(1)!!.pass); assertFalse("nowe-haslo" in screen()); answer(true)
        val s = app.db.source(1)!!; assertEquals(listOf("Moje", "http://tajny.serwer.example:8080", "tajny-login", "nowe-haslo", "tajny-agent"), listOf(s.name, s.url, s.user, s.pass, s.userAgent))
        assertTrue("podaj hasło", "/account?id=0" in post("/account", "t" to t, "id" to "0", "url" to "http://b.example", "user" to "x").header("Location")); assertEquals(1, app.db.sources().size)
        replies = { """{"user_info":{"auth":"0"}}""" }
        post("/account", "t" to t, "id" to "0", "url" to "http://b.example", "user" to "x", "pass" to "zle"); settle(); answer(true); settle(20); assertEquals("zapisane mimo odmowy serwera", 2, app.db.sources().size); assertEquals("x", app.db.source(2)!!.user); set("remove:2", ""); answer(true)
        // Closing the screen means no consent.
        set("remove:1", ""); c.pause(); settle(15); assertEquals(1, app.db.sources().size)
        c.resume(); settle(); cookie = ""; join(); set("remove:1", ""); answer(true); assertTrue(app.db.sources().isEmpty())
    }

    private fun form(id: Int = 0) = get("/account?id=$id").body
    private fun send(vararg f: Pair<String, String>) { post("/account", "t" to token(), *f); settle() }

    @Test fun accountIsSavedWithoutSurfshark() {
        join(); val guard = Net.guard; var asked = 0; replies = { asked++; """{"user_info":{"auth":"1","status":"Active"}}""" }
        Net.guard = { throw Vpn.Blocked("Brak połączenia z Surfsharkiem") }; Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, Vpn.State.DISCONNECTED)
        send("id" to "0", "name" to "Kino", "url" to "http://b.example:88/get. php?username=nowy-login&password=nowe-haslo&type=m3u_plus"); answer(true); settle(20)
        val s = app.db.sources().single { it.name == "Kino" }
        assertEquals(listOf("http://b.example:88", "nowy-login", "nowe-haslo", true), listOf(s.url, s.user, s.pass, s.xtream)); assertEquals("nic bez tunelu", 0, asked)
        assertTrue("Konto zapisane, czeka na Surfsharka" in screen()); val page = get("/?s=0").body
        assertTrue("zapisane, czeka na Surfsharka" in page && "Spróbuj ponownie" in page); assertFalse("nowe-haslo" in page || "nowy-login" in page)
        // The same account twice.
        send("id" to "0", "url" to "b.example:88", "user" to "nowy-login", "pass" to "inne"); answer(true); settle(20)
        assertEquals(2, app.db.sources().size); assertTrue("Takie konto już jest: Kino" in form())
        // After connecting it loads by itself.
        Net.guard = guard; Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, Vpn.State.CONFIRMED)
        val idle = java.util.concurrent.CountDownLatch(1); app.refreshDue { idle.countDown() }; repeat(100) { if (idle.count > 0) settle(1) }; assertTrue("ponawia po połączeniu", asked > 0)
    }

    @Test fun wrongNewDataKeepsTheListAndHistory() {
        join(); val db = app.db.writableDatabase; db.execSQL("UPDATE source SET updated=5"); db.execSQL("INSERT INTO hidden VALUES(1,1,'Filmy')"); val items = app.db.counts(1).toList()
        replies = { """{"user_info":{"auth":"0"}}""" }
        send("id" to "1", "pass" to "inne-haslo"); answer(true); settle(30)
        val s = app.db.source(1)!!; assertEquals("inne-haslo", s.pass); assertEquals(5L, s.updated); assertEquals(1, app.db.hiddenKeys(1).size); assertEquals(items, app.db.counts(1).toList())
        val page = get("/?s=0").body; for (x in secrets + "inne-haslo") assertFalse(x, x in page)
    }

    @Test fun typedAccountSurvivesNoAnswer() {
        join(); send("id" to "0", "name" to "Kino", "url" to "http://b.example", "user" to "nowy-login", "pass" to "nowe-haslo", "agent" to "")
        assertTrue("Czeka na potwierdzenie" in form()); answer(false); assertTrue("anulowany" in form()); assertEquals(1, app.db.sources().size)
        for (x in listOf("Kino", "http://b.example", "nowy-login")) assertTrue(x, "value=\"$x\"" in form()); assertFalse("nowe-haslo" in form() || "nowe-haslo" in screen())
        c.pause(); c.resume(); settle(); cookie = ""; join(); assertTrue("po nowym kodzie", "value=\"nowy-login\"" in form())
        val tv = Robolectric.buildActivity(SourcesActivity::class.java).setup().get(); settle(); assertTrue(listOf("Kino", "http://b.example", "nowy-login", "nowe-haslo").all { it in texts(tv.window.decorView) }); tv.finish()
        send("id" to "0", "name" to "Kino", "url" to "http://b.example", "user" to "nowy-login", "pass" to ""); answer(true); settle(20)
        assertEquals("nowe-haslo", app.db.sources().single { it.name == "Kino" }.pass); assertTrue(app.unsaved.isEmpty()); assertFalse("nowy-login" in form())
        // A link with a password and data already stored do not come back to the phone.
        send("id" to "0", "url" to "http://c.example/x?username=ktos&password=tajne-w-linku"); answer(false); assertFalse("tajne-w-linku" in form()); assertTrue("zapamiętane, zostaw puste" in form())
        send("id" to "0", "do" to "clear"); assertTrue(app.unsaved.isEmpty()); assertFalse("zapamiętane" in form())
        send("id" to "1", "pass" to "inne-haslo"); answer(false); val edit = form(1); assertTrue("anulowany" in edit); for (s in secrets + "inne-haslo") assertFalse(s, s in edit)
    }

    @Test fun seriesOpensAgainAfterAnError() {
        val s = Robolectric.buildActivity(SourcesActivity::class.java).setup().get(); val db = app.db.writableDatabase
        db.execSQL("INSERT INTO category(source,kind,name,raw,adult,hidden) VALUES(1,2,'S','S',0,0)")
        val i = Item::class.java.let { app.db.run { db.execSQL("INSERT INTO item VALUES(1,1,2,1,'Serial','serial','',0,0,0,0,0,'','1','','1:s:1','','','','','Serial',0)"); item(1)!! } }
        db.execSQL("ALTER TABLE state RENAME TO state2"); Play.click(s, i); settle(20); db.execSQL("ALTER TABLE state2 RENAME TO state")
        val at = Play::class.java.getDeclaredField("loading").apply { isAccessible = true }; assertEquals(0L, at.getLong(Play))
    }

    @Test fun numberOfAnotherCategoryAfterAnImport() {
        val db = app.db.writableDatabase; fun put(id: Int, raw: String) = db.execSQL("INSERT INTO category(id,source,kind,name,raw,adult,hidden) VALUES($id,1,1,'$raw','$raw',0,0)")
        put(1, "Sport"); put(2, "Kino"); app.db.readableDatabase.rawQuery("SELECT 1", null).close()
        // The import holds the database and gives the numbers the other way round.
        db.beginTransactionNonExclusive()
        val t = thread { app.db.setHidden(listOf(1), true) }; Thread.sleep(300)
        db.execSQL("DELETE FROM category"); put(1, "Kino"); put(2, "Sport"); db.setTransactionSuccessful(); db.endTransaction(); t.join(5_000)
        assertEquals(setOf("1:Sport"), app.db.hiddenKeys(1))
    }

    @Test fun missingNetworkListIsNotACrash() {
        c.pause(); a.home = { null }; c.resume(); settle(); assertNull(a.server); assertTrue("nie jest w sieci domowej" in screen())
        a.home = { HomeNet(InetAddress.getByName("127.0.0.1"), 32) }; shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2)); assertNotNull("wraca sam", a.server); assertFalse(server.stopped)
    }

    @Test fun configurationThroughThePhone() {
        val db = app.db; val two = db.addSource("Drugie", false, "file:x", "", "", "")
        for ((s, list) in listOf(1L to listOf("Filmy", "Kino", "Sport"), two to listOf("Serial A", "Serial B"))) for (c in list) db.writableDatabase.execSQL("INSERT INTO hidden VALUES(?,?,?)", arrayOf<Any>(s, 1, c))
        app.settings.minQuality = 2
        assertFalse("tylko dla wpuszczonego telefonu", "szybka-tv\"" in get("/${pl.szybkatv.data.Config.NAME}").body)
        join()
        val r = get("/${pl.szybkatv.data.Config.NAME}"); assertTrue("attachment" in r.header("Content-Disposition") && "json" in r.header("Content-Type")); for (s in secrets) assertFalse(s in r.body)
        db.unhideAll(); app.settings.minQuality = 0
        post("/config", "t" to token(), "v" to "nie json", "b" to "/config"); settle(); assertTrue("Nic się nie zmieniło" in get("/config").body)
        // The accounts have no lists yet, so somebody has to choose.
        fun load() { assertEquals(303, post("/config", "t" to token(), "v" to r.body, "b" to "/config").code); settle() }
        load(); assertTrue("Nie wiadomo na pewno" in get("/config").body); assertEquals(0, app.settings.minQuality)
        post("/config", "t" to token(), "do" to "pick", "p0" to "1", "p1" to "1"); settle(); assertTrue("tylko raz" in get("/config").body)
        post("/config", "t" to token(), "do" to "pick", "p0" to "1", "p1" to "$two"); settle(); assertTrue("ukryte kategorie: 3" in shadowOf(ShadowDialog.getLatestDialog() as AlertDialog).message.toString()); assertEquals("czeka na OK na telewizorze", 0, app.settings.minQuality)
        answer(true); assertEquals(2, app.settings.minQuality); assertEquals(listOf(3, 2), listOf(1L, two).map { db.hiddenKeys(it).size })
        assertTrue("Cofnij wczytanie" in get("/config").body); post("/config", "t" to token(), "do" to "undo"); settle(); answer(true); assertEquals(0, app.settings.minQuality); assertEquals(0, db.hiddenKeys(1).size)
        // Only this address takes a long body, and only from the phone that has been let in.
        val big = "x".repeat(700_000); assertEquals(303, post("/config", "t" to token(), "v" to big).code); assertEquals(413, post("/set", "t" to token(), "v" to big).code); assertEquals(413, post("/config", "v" to big, jar = "obcy").code)
    }

    /** Several megabytes and tens of thousands of categories, over Wi-Fi so slow that it takes longer than an ordinary request may. */
    @Test fun hugeConfigurationOverSlowWifi() {
        join(); val db = app.db.writableDatabase; db.execSQL("INSERT INTO hidden VALUES(1,1,'Filmy')")
        val names = (0 until 60_000).map { "Kategoria z bardzo długą nazwą, żeby plik był naprawdę duży, numer $it" }
        val o = org.json.JSONObject(pl.szybkatv.data.Config.text(app)); val list = o.getJSONArray("lists").getJSONObject(0); list.getJSONObject("hidden").put("movies", org.json.JSONArray(names))
        val text = o.toString(); assertTrue(text.length > 4_000_000)
        val body = ("t=${token()}&v=" + URLEncoder.encode(text, "UTF-8")).toByteArray()
        val f = FutureTask { Socket("127.0.0.1", server.port).use { s ->
            val out = s.getOutputStream(); out.write("POST /config HTTP/1.1\r\nHost: ${host()}\r\nCookie: s=$cookie\r\nOrigin: http://${host()}\r\nContent-Type: application/x-www-form-urlencoded\r\nContent-Length: ${body.size}\r\n\r\n".toByteArray())
            for (n in 0 until 3) { out.write(body, body.size / 3 * n, if (n == 2) body.size - body.size / 3 * 2 else body.size / 3); out.flush(); Thread.sleep(3_000) }
            s.soTimeout = 20_000; s.getInputStream().readBytes().toString(Charsets.UTF_8)
        } }
        thread { f.run() }; while (!f.isDone) settle(1)
        assertTrue(f.get().take(200), f.get().startsWith("HTTP/1.1 303")); settle()
        val page = get("/config").body; assertTrue("Nie wiadomo na pewno" in page && "60000 ukrytych" in page)
        post("/config", "t" to token(), "do" to "pick", "p0" to "1"); settle(); answer(true)
        for (n in 0 until 200) if (app.db.hiddenKeys(1).size < 60_000) settle(5)
        assertEquals(60_000, app.db.hiddenKeys(1).size)
    }

    @Test fun formWithAFileIsNeverRefreshed() {
        join(); assertTrue("data-still" in get("/config").body)
        app.settings.minQuality = 2; val t = pl.szybkatv.data.Config.text(app); app.settings.minQuality = 0
        post("/config", "t" to token(), "v" to t); settle(); val wait = get("/config").body; assertFalse("wynik ma się pokazać sam", "data-still" in wait || "type=file" in wait); assertTrue("Potwierdź na telewizorze" in wait)
        answer(true); settle(); assertEquals(2, app.settings.minQuality); assertTrue("data-still" in get("/config").body)
    }

    @Test fun surfsharkHidingTheTvIsExplainedAtOnce() {
        val link = Vpn::class.java.getDeclaredField("link").apply { isAccessible = true }
        fun routes(vararg to: String) = android.net.LinkProperties().also { l ->
            val prefix = Class.forName("android.net.IpPrefix").getDeclaredConstructor(String::class.java).apply { isAccessible = true }
            val route = Class.forName("android.net.RouteInfo").getDeclaredConstructor(Class.forName("android.net.IpPrefix"), InetAddress::class.java, String::class.java).apply { isAccessible = true }
            val add = l.javaClass.getMethod("addRoute", Class.forName("android.net.RouteInfo")); for (x in to) add.invoke(l, route.newInstance(prefix.newInstance(x), null, null))
        }
        val home = HomeNet(InetAddress.getByName("192.168.5.122"), 24)
        // The routes seen on a TV with "Discover on LAN": everything but the home network.
        link.set(app.vpn, routes("0.0.0.0/1", "128.0.0.0/2", "192.168.0.0/22", "192.168.4.0/24")); assertFalse(app.vpn.hides(home))
        link.set(app.vpn, null); assertFalse(app.vpn.hides(home))
        link.set(app.vpn, routes("0.0.0.0/0")); assertTrue(app.vpn.hides(home))
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2)); assertTrue(PhoneActivity.BLOCKED in screen())
        join(); shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(2)); assertFalse("telefon już się połączył", PhoneActivity.BLOCKED in screen())
    }

    @Test fun countryOfTheConnection() {
        val v = app.vpn; val state = Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }
        val none = Class.forName("pl.szybkatv.data.Tunnel").let { c -> val k = c.getDeclaredField("Companion").apply { isAccessible = true }.get(null); k.javaClass.getDeclaredMethod("getNone").apply { isAccessible = true }.invoke(k) }
        fun ask(body: String?) { v.question = { body ?: throw java.io.IOException("x") }
            val g = Vpn::class.java.getDeclaredField("generation").apply { isAccessible = true }.getInt(v)
            Vpn::class.java.declaredMethods.first { it.name == "attempt" }.apply { isAccessible = true }.invoke(v, none, g, 3); state.set(v, Vpn.State.CONFIRMED); settle(2) }
        fun body(code: String) = """{"ip":"1.2.3.4","countryCode":"$code","city":"X","secured":true}"""
        assertEquals("jeszcze nieznany", "Surfshark", Status.place(app))
        ask(body("PL")); assertEquals("Polska", Status.place(app)); ask(body("HU")); assertEquals("Węgry", Status.place(app))
        ask(null); assertEquals("to samo połączenie", "Węgry", Status.place(app))
        for (x in listOf("", "ZZ", "XQ", "<b>")) { ask(body(x)); assertEquals(x, "Surfshark", Status.place(app)) }
        ask(body("HU")); state.set(v, Vpn.State.DISCONNECTED); assertEquals("Surfshark", Status.place(app)); assertEquals("rozłączony", Status.vpn(app))
        // A new connection knows nothing about the previous one.
        Vpn::class.java.declaredMethods.first { it.name == "update" }.apply { isAccessible = true }.invoke(v, null); state.set(v, Vpn.State.CONFIRMED); assertNull(v.place); assertEquals("Surfshark", Status.place(app))
    }

    @Test fun errorHistoryOnThePhone() {
        app.errors.clear(); app.errors.add(Errors.Area.EPISODES, "Nie <udało> się", HttpError(503, 0), "Moje", "Bunt"); app.errors.add(Errors.Area.GUIDE, "Program", java.io.IOException("http://tajny.serwer.example:8080/x?p=tajne-haslo"))
        assertFalse("Bunt" in get("/${Errors.FILE}").body); join()
        val p = get("/errors?a=-1").body; assertTrue("Nie &lt;udało&gt; się" in p && "HttpError HTTP 503" in p && "Kopiuj" in p); assertFalse("Bunt" in get("/errors?a=${Errors.Area.GUIDE.ordinal}").body)
        val f = get("/${Errors.FILE}"); assertTrue("text/plain" in f.header("Content-Type") && "Bunt" in f.body); for (s in secrets) assertFalse(s in f.body || s in p)
        assertEquals("/errors?a=-1", post("/errors", "t" to token(), "do" to "clear", "b" to "/errors?a=-1").header("Location")); assertTrue(app.errors.list().isEmpty())
    }

    @Test fun keyFromThePhone() {
        join(); val key = "eyJnowy.eyJnowy.nowy_klucz"
        set("tmdb", key); settle(20); assertEquals(key, app.settings.tmdbToken); assertFalse(key in get("/?s=5").body); assertTrue("zapisany" in get("/?s=5").body); assertFalse(key in screen())
        assertFalse(ShadowLog.getLogs().any { key in it.msg.orEmpty() })
    }

    @Test fun codeIsReadable() {
        val b = PhoneActivity.draw(server.link); val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        val read = com.google.zxing.qrcode.QRCodeReader().decode(com.google.zxing.BinaryBitmap(com.google.zxing.common.HybridBinarizer(com.google.zxing.RGBLuminanceSource(b.width, b.height, px))))
        assertEquals(server.link, read.text)
    }
}
