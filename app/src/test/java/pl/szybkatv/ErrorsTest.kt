package pl.szybkatv

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config as Setup
import org.robolectric.shadows.ShadowDialog
import pl.szybkatv.core.Scrub
import pl.szybkatv.data.*
import pl.szybkatv.ui.*
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.Base64
import kotlin.concurrent.thread

/** The error history: what is recorded, how it is merged and above all what never gets there. */
@RunWith(RobolectricTestRunner::class)
@Setup(sdk = [34], application = App::class, qualifiers = "pl-w960dp-h540dp-land-xhdpi")
class ErrorsTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val db get() = app.db
    private val all get() = app.errors.list()
    private fun settle(n: Int = 12) = repeat(n) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idle() }
    private val login = "jan ko+wal/ski"; private val pass = "p@ss&słowo=1%"; private val key = "0123456789abcdef0123456789abcdef"; private val host = "tajny.serwer-tv.example"
    private var id = 0L

    @Before fun start() { app.errors.clear(); id = db.addSource("Moje konto", true, "http://$host:8080", login, pass, ""); app.settings.tmdbToken = key; app.settings.guideUrl = "https://epg.example/x.xml?user=epglogin&k=epg%20haslo" }

    private fun forms(s: String) = listOf(s, s.uppercase(), URLEncoder.encode(s, "UTF-8"), URLEncoder.encode(s, "UTF-8").lowercase(), URLEncoder.encode(s, "UTF-8").replace("+", "%20"), URLEncoder.encode(URLEncoder.encode(s, "UTF-8"), "UTF-8"),
        s.toByteArray().joinToString("") { "%%%02x".format(it) }, Base64.getEncoder().encodeToString(s.toByteArray()))
    private val secrets get() = listOf(login, pass, key, host, "epglogin", "epg haslo", "epg.example")

    @Test fun nothingSecretIsStored() {
        val ways = secrets.flatMap(::forms)
        val urls = listOf("http://$host:8080/live/${URLEncoder.encode(login, "UTF-8")}/x/1.ts", "$host:8080", "failed to connect to $host/203.0.113.7 (port 8080) from /10.8.0.2 (port 40000) after 10000ms", "unexpected end of stream on http://$host:8080/...", "2001:db8::17:5", "[fe80::1%wlan0]:80", "/player_api.php?username=a&password=b", "username=zzztop&password=zzzpass")
        for (t in ways + urls) {
            app.errors.add(Errors.Area.PLAY, "Błąd $t", IOException("coś $t dalej", UnknownHostException(t)), "Konto $t", "Film $t", more = "x $t")
            app.errors.add(Errors.Area.APP, "Zadanie", IllegalStateException(t))
        }
        app.errors.add(Errors.Area.LIST, "Lista", IOException("brak odpowiedzi od inny-host.example.org:81"))
        val text = Errors.text(all); val raw = File(app.getDatabasePath("errors.db").path).let { app.errors.list(); it.readBytes().toString(Charsets.ISO_8859_1) }
        for (s in secrets) for (f in forms(s).filter { it.length > 5 }) { assertFalse("$f w: " + text.lines().firstOrNull { it.contains(f, true) }, text.contains(f, ignoreCase = true)); assertFalse("w pliku: $f", raw.contains(f, ignoreCase = true)) }
        for (s in listOf("203.0.113.7", "10.8.0.2", "2001:db8", "fe80", "zzztop", "zzzpass", "inny-host", "://", "player_api")) assertFalse(s, text.contains(s, ignoreCase = true))
        assertTrue("reszta zostaje", "coś" in text && "UnknownHostException" in text)
    }

    @Test fun ordinaryTextStays() {
        val s = Scrub(listOf("ab", "tajne"))
        for (t in listOf("Mr. Robot S1 O2", "S.W.A.T. 2017", "9-1-1", "12:30:45", "Abba: absolutnie 1.2.3", "TVN 24 HD")) assertEquals(t, s.name(t))
        assertEquals("[ukryte] i x[ukryte]x", s.name("ab i xTAJNEx"))
        assertEquals("HTTP 403, timeout after 10000ms", s.text("HTTP 403, timeout after 10000ms"))
        val long = "a=b&".repeat(50_000) + "?" + "x.".repeat(50_000); val t = System.nanoTime(); s.text(long); assertTrue((System.nanoTime() - t) / 1_000_000 < 1500)
    }

    @Test fun typedButNotSavedAccountStaysHidden() {
        app.errors.hide("http://nowy-serwer.example/get.php?username=nowylogin&password=nowehaslo&type=m3u_plus")
        app.errors.add(Errors.Area.ACCOUNT, "Nie działa", IOException("nowylogin nowehaslo nowy-serwer m3u_plus"))
        val t = Errors.text(all); assertFalse("nowylogin" in t || "nowehaslo" in t); assertTrue("m3u_plus" in t)
    }

    @Test fun sameErrorsBecomeOneEntry() {
        val e = { IOException("Serwer nie odpowiada", ConnectException("x")) }
        app.errors.add(Errors.Area.EPISODES, "Nie udało się pobrać odcinków", e(), "K", "Bunt", ms = 10_012, attempt = 1)
        app.errors.add(Errors.Area.EPISODES, "Nie udało się pobrać odcinków", e(), "K", "Bunt", ms = 9_000, attempt = 2)
        val one = all.single(); assertEquals(2, one.count); assertTrue(one.last >= one.first)
        for (t in listOf("ConnectException", "etap: łączenie", "próba: 2", "czas: 9000 ms", "Surfshark: ", "aplikacja: 0.")) assertTrue(t + "\n" + one.detail, t in one.detail)
        app.errors.add(Errors.Area.EPISODES, "Nie udało się pobrać odcinków", HttpError(404, 0), "K", "Bunt")
        app.errors.add(Errors.Area.EPISODES, "Nie udało się pobrać odcinków", e(), "K", "Bunt")
        assertEquals("tylko pod rząd", listOf(1, 1, 2), all.map { it.count })
        repeat(5) { app.errors.add(Errors.Area.IMAGES, "Obrazek", HttpError(404, 0)); app.errors.add(Errors.Area.IMAGES, "Obrazek", HttpError(500, 0)) }
        assertEquals("obrazki nie zalewają historii", listOf(5, 5), app.errors.list(Errors.Area.IMAGES).map { it.count })
    }

    @Test fun purposeIsNotAnError() {
        for (e in listOf(Halted(), IOException("x", Halted()), java.io.InterruptedIOException("x").initCause(InterruptedException()))) app.errors.add(Errors.Area.LIST, "x", e)
        app.errors.add(Errors.Area.LIST, "x", Vpn.Blocked("x")); assertTrue(all.isEmpty())
        app.errors.add(Errors.Area.EPISODES, "x", Vpn.Blocked("x")); assertTrue("etap: blokada" in all.single().detail)
    }

    @Test fun onlyTheLast500AndTwoWeeks() {
        app.errors.add(Errors.Area.APP, "stary"); app.errors.list()
        android.database.sqlite.SQLiteDatabase.openDatabase(app.getDatabasePath("errors.db").path, null, 0).use { it.execSQL("UPDATE error SET last=last-15*86400000") }
        repeat(520) { app.errors.add(Errors.Area.APP, "nr $it") }
        val l = all; assertEquals(500, l.size); assertEquals("nr 519", l[0].text); assertEquals("nr 20", l.last().text)
        app.errors.clear(); assertTrue(all.isEmpty())
    }

    @Test fun stages() {
        fun s(e: Throwable) = Errors.stage(IOException("Serwer nie odpowiada", e))
        assertEquals(listOf("DNS", "łączenie", "łączenie", "nagłówki", "odczyt", "nagłówki", "szyfrowanie", ""), listOf(s(UnknownHostException()), s(ConnectException()), s(SocketTimeoutException("failed to connect to /1.2.3.4")), s(SocketTimeoutException("timeout")),
            Errors.stage(Net.Cut(SocketTimeoutException("timeout"))), Errors.stage(HttpError(403, 0)), s(javax.net.ssl.SSLHandshakeException("x")), Errors.stage(IllegalStateException())))
    }

    @Test fun crashIsVisibleAfterRestart() {
        // The record is made by the handler itself; the system one is replaced so that the test survives.
        val system = Thread.getDefaultUncaughtExceptionHandler()
        try {
            var passed = false
            Thread.setDefaultUncaughtExceptionHandler { _, _ -> passed = true }
            app.errors.watch(); app.errors.list()
            thread(name = "http://$host") { throw StackOverflowError("przy $pass na $host") }.join()
            assertTrue("system też się dowie", passed)
        } finally { Thread.setDefaultUncaughtExceptionHandler(system) }
        app.errors.start()
        val e = all.single(); assertEquals("Aplikacja się zamknęła: StackOverflowError", e.text); assertTrue(e.detail, "ErrorsTest" in e.detail && "Surfshark: " in e.detail)
        assertFalse(host in e.whole() || pass in e.whole())
        app.errors.start(); assertEquals("tylko raz", 1, all.size)
    }

    private fun texts(v: View): List<String> = if (!v.isShown) emptyList() else if (v is ViewGroup) (0 until v.childCount).flatMap { texts(v.getChildAt(it)) } else listOf((v as? TextView)?.text?.toString().orEmpty())

    @Test fun screen() {
        app.errors.add(Errors.Area.EPISODES, "Nie udało się pobrać odcinków", HttpError(503, 0), "Moje konto", "Bunt"); app.errors.add(Errors.Area.UPDATE, "Nie udało się sprawdzić aktualizacji")
        val a = Robolectric.buildActivity(ErrorsActivity::class.java).setup().get(); settle()
        val t = texts(a.window.decorView); assertTrue("$t", "Nie udało się pobrać odcinków" in t && "odcinki  ·  Moje konto  ·  Bunt" in t)
        fun list(v: View): StableList? = v as? StableList ?: (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { list(g.getChildAt(it)) } }
        val l = list(a.window.decorView)!!; l.performItemClick(l.getChildAt(1), 1, 1); settle(3)
        val d = texts(ShadowDialog.getLatestDialog().window!!.decorView).joinToString("\n"); assertTrue(d, "HttpError HTTP 503" in d && "Nie udało się pobrać odcinków" in d)
        assertTrue(Options(app).section(Options.SECTIONS.size - 1).any { it.id == "errors" }); assertFalse("błąd" in Config.text(app))
    }

    // ---------- Episodes ----------

    /** A local account server; the script gives the answers in turn, the last one repeats. null: the connection breaks. */
    private fun server(vararg answers: Pair<Int, String>?): Pair<ServerSocket, () -> Int> {
        val s = ServerSocket(0); var n = 0
        thread(isDaemon = true) { try { while (true) s.accept().use { c ->
            val r = c.getInputStream().bufferedReader(); while (r.readLine().orEmpty().isNotEmpty()) Unit
            answers[(n++).coerceAtMost(answers.size - 1)]?.let { (code, body) -> val b = body.toByteArray(); c.getOutputStream().run { write("HTTP/1.1 $code X\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush() } }
        } } catch (e: IOException) { } }
        return s to { n }
    }
    /** Closes the server and waits until it really is: a thread still inside accept() takes one more connection after close(). */
    private fun gone(s: ServerSocket) {
        val port = s.localPort; s.close()
        for (n in 1..100) try { java.net.Socket("127.0.0.1", port).close(); Thread.sleep(20) } catch (e: IOException) { return }
        fail("serwer dalej przyjmuje połączenia")
    }
    private val good = """{"info":{"name":"Bunt"},"episodes":{"1":[{"id":"11","episode_num":1,"title":"Raz","container_extension":"mkv"},{"id":"12","episode_num":2,"title":"Dwa","container_extension":"mkv"}]}}"""
    private fun direct() { Net.guard = {}; val c = okhttp3.OkHttpClient(); Net.client = { c } }
    private fun series(source: Long) = Item(1, source, pl.szybkatv.core.Kind.SERIES, "Bunt", "", 0, 0, 0f, "", "7", "", "$source:2:7", "", "", false, 0, 0, 0, false, "", emptyList(), 0)
    private fun point(s: ServerSocket) = db.updateSource(id, "Moje konto", true, "http://127.0.0.1:${s.localPort}", login, pass, "")

    @Test fun episodesAreRetriedAndKept() {
        direct()
        val (s, asked) = server(null, 200 to good, 503 to "", 503 to "", 403 to "")
        point(s)
        val first = Play.fetch(app, series(id)); assertEquals(2, first.details!!.episodes.size); assertEquals("", first.why); assertTrue(asked() >= 2)
        val saved = Play.fetch(app, series(id)); assertEquals("zapisana lista", 2, saved.details!!.episodes.size); assertTrue(saved.why, saved.why.startsWith("Serwer konta „Moje konto” odpowiedział kodem 503.") && "zapisaną wcześniej" in saved.why)
        app.episodes.clear(); val n = asked()
        val none = Play.fetch(app, series(id)); assertNull(none.details); assertEquals("Serwer konta „Moje konto” odmówił dostępu (kod 403).", none.why); assertEquals("odmowa nie jest ponawiana", n + 1, asked())
        gone(s)
        val dead = Play.fetch(app, series(id)); assertEquals("Serwer konta „Moje konto” nie odpowiada.", dead.why)
        val l = app.errors.list(Errors.Area.EPISODES); assertEquals("Bunt", l[0].title); assertTrue(l[0].detail, "etap: łączenie" in l[0].detail && "próba: 2" in l[0].detail); assertTrue(l.any { "HTTP 503" in it.detail })
        assertFalse("127.0.0.1" in Errors.text(l))
    }

    @Test fun interruptedListContinuesWhereItStopped() {
        direct(); val asked = ArrayList<String>()
        val s = ServerSocket(0); var stopAt = "get_vod_streams"
        thread(isDaemon = true) { try { while (true) s.accept().use { c ->
            val r = c.getInputStream().bufferedReader(); val first = r.readLine().orEmpty(); while (r.readLine().orEmpty().isNotEmpty()) Unit
            val act = Regex("action=(\\w+)").find(first)?.groupValues?.get(1) ?: "login"; asked += act
            if (act == stopAt) { stopAt = ""; Net.halted = true }
            val b = (when (act) { "login" -> """{"user_info":{"auth":"1","status":"Active"}}"""; "get_live_streams" -> """[{"stream_id":5,"name":"PL | Kanal","category_id":"1"}]"""; else -> "[]" }).toByteArray()
            try { c.getOutputStream().run { write("HTTP/1.1 200 X\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(b); flush() } } catch (e: IOException) { }
        } } catch (e: IOException) { } }
        point(s)
        assertThrows(Halted::class.java) { Importer(app, db) {}.run(db.source(id)!!) }
        Net.halted = false; asked.clear(); Importer(app, db) {}.run(db.source(id)!!)
        assertFalse("kanały są już na dysku", "get_live_streams" in asked); assertTrue("get_vod_streams" in asked && "get_series" in asked)
        assertEquals(1, db.counts(id)[0]); assertTrue("po sukcesie nic nie zostaje", File(app.cacheDir, "import").listFiles().orEmpty().isEmpty())
        // The viewer's own "OK interrupts" keeps the previous list.
        app.settings.setAttempts(id, null); Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, Vpn.State.CONFIRMED)
        app.errors.clear(); app.refresh(db.source(id)!!); app.stopRefresh(); val end = System.currentTimeMillis() + 5000; while (app.isImporting && System.currentTimeMillis() < end) settle(2)
        assertFalse(app.isImporting); assertEquals(1, db.counts(id)[0]); assertTrue("przerwanie to nie błąd", app.errors.list(Errors.Area.LIST).isEmpty()); s.close()
    }

    @Test fun oneQuestionAtATime() {
        direct(); val now = java.util.concurrent.atomic.AtomicInteger(); val most = java.util.concurrent.atomic.AtomicInteger()
        (1..4).map { thread { Net.turn("http://jeden.example/x", 5_000) { most.accumulateAndGet(now.incrementAndGet(), ::maxOf); Thread.sleep(30); now.decrementAndGet() } } }.forEach { it.join() }
        assertEquals(1, most.get())
        val hold = thread { Net.turn("http://jeden.example/x", 0) { Thread.sleep(1500) } }; Thread.sleep(100)
        val t = System.nanoTime(); Net.turn("http://jeden.example/y", 200) { }; assertTrue("nie czeka bez końca", (System.nanoTime() - t) / 1_000_000 in 150..1200); hold.join()
    }
}
