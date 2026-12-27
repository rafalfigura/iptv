package pl.szybkatv

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ScrollView
import android.widget.TextView
import okhttp3.OkHttpClient
import okhttp3.Request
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
import pl.szybkatv.core.*
import pl.szybkatv.data.*
import pl.szybkatv.ui.*
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.time.Duration
import kotlin.concurrent.thread

/** Tells a dead server from a dead internet, and shows everything it knows. */
@RunWith(RobolectricTestRunner::class)
@Setup(sdk = [34], application = App::class, qualifiers = "w960dp-h540dp-land-xhdpi")
class MonitorTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val m get() = app.monitor
    @Volatile private var internet = true

    @Before fun start() {
        app.errors.clear(); m.clear()
        Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, Vpn.State.CONFIRMED)
        app.probe.question = { if (!internet) throw IOException("cisza") }
    }

    private fun settle() = repeat(8) { Thread.sleep(15); shadowOf(Looper.getMainLooper()).idle() }
    /** Half a second at a time, as in the player. */
    private fun pass(ms: Long, still: Boolean) = repeat((ms / 500).toInt()) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500)); m.tick(still); if (it % 6 == 0) settle() }

    /** Accepts connections and does with them what the test says. */
    private fun server(act: (java.net.Socket) -> Unit): ServerSocket = ServerSocket(0).also { s ->
        thread(isDaemon = true) { try { while (true) { val c = s.accept(); thread(isDaemon = true) { try { val r = c.getInputStream().bufferedReader(); while (r.readLine().orEmpty().isNotEmpty()) Unit; act(c) } catch (e: IOException) { } } } } catch (e: IOException) { } }
    }
    private fun read(s: ServerSocket, line: Line.Stream) = line.newCall(Request.Builder().url("http://127.0.0.1:${s.localPort}/film").build()).execute().use { it.body!!.bytes() }

    @Test fun judge() {
        fun blame(vararg p: Pulse, speed: Double? = null) = Judge.of(null, p.toList(), speed).blame
        assertEquals(Blame.SERVER, blame(Pulse(80))); assertEquals(Blame.INTERNET, blame(Pulse(80), Pulse(-1))); assertEquals(Blame.VPN, blame(Pulse(-1, vpn = false)))
        assertEquals(Blame.UNKNOWN, blame()); assertEquals(Blame.INTERNET, blame(Pulse(4_000), speed = 1.0)); assertEquals(Blame.SERVER, blame(Pulse(80), speed = 1.0))
        assertTrue("siecią domową" in Judge.of(null, listOf(Pulse(-1, home = HomeLink.NONE))).why)
        assertEquals("serwer 2, internet 1", Blame.count(listOf(Blame.INTERNET, Blame.SERVER, Blame.SERVER)))
        assertEquals(listOf("4 s", "1 min", "1 min 20 s", "2 godz. 5 min"), listOf(4_000L, 60_000L, 80_000L, 7_500_000L).map(Judge::time))
    }

    @Test fun someErrorsSpeakForThemselves() {
        fun blame(e: Throwable) = Causes.certain(IOException("x", e))?.blame
        assertEquals(Blame.SERVER, blame(EOFException("\\n not found: limit=0 content=…"))); assertEquals(Blame.SERVER, blame(HttpError(502, 0))); assertEquals(Blame.ACCOUNT, blame(HttpError(458, 0)))
        assertEquals(Blame.SERVER, blame(ConnectException("failed (ECONNREFUSED)"))); assertEquals(Blame.VPN, blame(Vpn.Blocked("x")))
        for (e in listOf(SocketTimeoutException("timeout"), UnknownHostException("DNS nie odpowiada"), EOFException("\\n not found: limit=12 content=48…"), java.net.SocketException("Connection reset"))) assertNull("$e", blame(e))
    }

    @Test fun nothingLooksCutOff() {
        app.errors.add(Errors.Area.PLAY, "Serwer nie odpowiada.", IOException("unexpected end of stream on http://tajny.example:80/...", EOFException("\\n not found: limit=0 content=…")))
        val d = app.errors.list().single().detail
        assertTrue(d, "nie przysłał ani jednego bajtu" in d && "unexpected end of stream" in d); assertFalse(d, "…" in d || "..." in d || "tajny" in d)
        app.errors.add(Errors.Area.PLAY, "Długi", IOException("słowo ".repeat(200) + "koniec")); assertTrue("koniec" in app.errors.list().first().detail)
    }

    @Test fun everyRepetitionIsKept() {
        for (n in 1..13) app.errors.add(Errors.Area.PLAY, "Serwer nie odpowiada.", SocketTimeoutException("timeout"), attempt = n, ms = n * 1000L, verdict = Verdict(if (n > 11) Blame.INTERNET else Blame.SERVER, "powód $n"), steps = "serwer: DNS $n ms")
        val e = app.errors.list().single()
        assertEquals(13, e.count); assertEquals(13, e.times.size); assertEquals("serwer 11, internet 2", e.blamed())
        for (n in 1..13) assertTrue("$n", "powód $n\n" in e.more() && "próba: $n, czas: ${n}000 ms" in e.more())
        repeat(120) { app.errors.add(Errors.Area.PLAY, "Serwer nie odpowiada.", SocketTimeoutException("timeout")) }
        assertEquals(Errors.TIMES, app.errors.list().single().times.size); assertTrue("zapisane ostatnie 100 z 133" in app.errors.list().single().more())
        app.errors.clear(); app.errors.add(Errors.Area.PLAY, "Nowy"); assertEquals(1, app.errors.list().single().times.size)
    }

    @Test fun silentServerAndSilentInternet() {
        for (works in listOf(true, false)) {
            internet = works; m.clear()
            // Sends the beginning and goes silent.
            val s = server { c -> c.getOutputStream().run { write("HTTP/1.1 200 X\r\nContent-Length: 1000000\r\n\r\n".toByteArray()); write(ByteArray(5000)); flush() }; Thread.sleep(30_000) }
            val stream = Line(app.meter) { OkHttpClient() }.open(null, 1)
            m.begin("Film", "Konto", false)
            val t = thread { try { read(s, stream) } catch (e: IOException) { } }
            val end = System.currentTimeMillis() + 5_000; while (app.meter.bytes.get() < 5000 && System.currentTimeMillis() < end) Thread.sleep(10)
            settle(); m.tick(false); m.ready()
            pass(6_000, still = false); pass(4_000, still = true)
            stream.close(); t.join(5_000); settle(); m.tick(false); m.end(); settle()
            val p = m.list().single(); val e = p.events.single()
            assertEquals(e.why, if (works) Blame.SERVER else Blame.INTERNET, e.blame); assertEquals("Obraz stał 4 s", e.text); assertTrue("${e.ms}", e.ms in 9_000..11_000)
            assertFalse("zamknięcie przez aplikację to nie błąd", "błąd" in e.detail); assertTrue("${p.bytes}", p.bytes >= 5000)
            s.close(); Thread.sleep(2_100) // the previous answer about the internet is remembered for 2 s
        }
    }

    @Test fun serverThatHangsUp() {
        val s = server { it.close() }
        m.begin("Film", "", false)
        try { read(s, Line(app.meter) { OkHttpClient() }.open(null, 1)); fail() } catch (e: IOException) {
            settle(); var v: Verdict? = null; m.failed(e) { v = it }; assertEquals(Blame.SERVER, v?.blame)
        }
        m.end(); settle(); val e = m.list().single().events.single()
        assertEquals("ten sam błąd raz", 1, Regex("błąd: ").findAll(e.detail).count()); assertTrue(e.detail, "serwer: " in e.detail && "nie przyszła" in e.detail); assertFalse("127.0.0.1" in e.detail)
        s.close()
    }

    @Test fun quietViewingAndZapping() {
        m.begin("Przeskoczony", "", true); m.ready(); pass(2_000, false); m.end()
        m.begin("Oglądany", "", true); m.ready(); pass(20_000, false); m.end()
        val p = m.list().single(); assertEquals("Oglądany", p.title); assertTrue(p.events.isEmpty()); assertEquals("Ostatnia doba: bez przerw.", Monitor.summary(listOf(p)))
        // Waiting after seeking is nobody's fault.
        m.clear(); m.begin("Przewijany", "", false); m.ready(); m.seeking(); pass(2_000, true); m.ready(); pass(15_000, false); m.end(); assertTrue(m.list().single().events.isEmpty())
    }

    private fun views(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { views(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = views(v).filterIsInstance<TextView>().joinToString("\n") { it.text }

    @Test fun screens() {
        m.begin("Bunt S1 O2", "Moje konto", false); m.ready(); pass(2_000, false); m.failed(HttpError(503, 0)) {}; pass(3_000, true); pass(20_000, false); m.end(); settle()
        val a = Robolectric.buildActivity(AnalysisActivity::class.java).setup().get(); settle()
        val t = texts(a.window.decorView); assertTrue(t, "przerwy: serwer 1" in t && "Bunt S1 O2" in t && "Ostatnia doba" in t)
        views(a.window.decorView).filterIsInstance<StableList>().single().let { it.performItemClick(it.getChildAt(0), 0, 0) }; settle()
        val d = ShadowDialog.getLatestDialog().window!!.decorView; assertTrue(texts(d), "Winny: serwer." in texts(d) && "Obraz stał 3 s" in texts(d))
        // Long texts are read with up and down.
        val long = Dialogs.long(a, "Tytuł", (1..200).joinToString("\n") { "wiersz $it" }); settle()
        val scroll = views(long.window!!.decorView).filterIsInstance<ScrollView>().first { it.isFocusable && "wiersz 200" in texts(it) }
        assertTrue(scroll.isFocused); val before = scroll.scrollY
        scroll.executeKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, android.view.KeyEvent.KEYCODE_DPAD_DOWN)); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1)); scroll.computeScroll()
        assertTrue("przewija się", scroll.scrollY > before)
        assertTrue(Options(app).section(Options.SECTIONS.indexOf("Odtwarzanie i napisy")).any { it.id == "analysis" })
    }

    @Test fun traffic() {
        var now = 100_000_000_000L; val t = Traffic { now }
        assertTrue(t.shot().empty)
        val r = t.open("film (mkv)", "GET"); r.code = 200; r.wait = 130; t.got(r, 12_500_000); now += 10_000; t.got(r, 25_000_000); now += 10_000
        val s = t.shot(); assertEquals(Traffic.COUNT, s.speed.size); assertEquals(listOf(10.0, 20.0), s.speed.takeLast(2)); assertEquals(130L, s.typical); assertEquals(37_500_000L, s.requests.single().bytes)
        now += Traffic.SPAN + 20_000; assertEquals("trwające zostaje", 1, t.shot().requests.size); assertTrue(t.shot().speed.all { it == 0.0 })
        t.close(r); now += Traffic.SPAN + 1; assertTrue(t.shot().empty)
        assertEquals(listOf(200.0, 500.0, 1000.0, 20.0), listOf(Traffic.top(90.0, 200.0), Traffic.top(210.0, 200.0), Traffic.top(501.0, 200.0), Traffic.top(12.0, 5.0)))
        assertEquals(listOf("film (mkv)", "strumień", "spis fragmentów (m3u8)"), listOf("/movie/login/haslo/7.mkv", "/live/login/haslo.x/9", "/a/b.m3u8").map(Traffic::kind))
    }

    @Test fun requestsAndResponses() {
        val body = ByteArray(40_000)
        val s = server { c -> c.getOutputStream().run { write("HTTP/1.1 200 OK\r\nContent-Type: video/x-matroska\r\nX-Secret: abc\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(body); flush() }; c.close() }
        val line = Line(app.meter) { OkHttpClient() }
        assertEquals(body.size, line.open(null, 1).newCall(Request.Builder().url("http://127.0.0.1:${s.localPort}/movie/login/haslo/7.mkv").header("Range", "bytes=0-").build()).execute().use { it.body!!.bytes().size })
        val one = app.meter.traffic.shot().requests.last()
        assertEquals(200, one.code); assertEquals(40_000L, one.bytes); assertTrue(one.wait >= 0 && one.end > 0 && !one.bad)
        for (t in listOf("Range: bytes=0-", "film (mkv)")) assertTrue(one.asked, t in one.asked); assertTrue(one.answer, "Content-Type: video/x-matroska" in one.answer)
        for (t in listOf("login", "haslo", "127.0.0.1", "Secret")) assertFalse(t, t in one.asked + one.answer + one.steps)
        s.close()
        val dead = server { it.close() }; try { read(dead, line.open(null, 1)); fail() } catch (e: IOException) { }
        val bad = app.meter.traffic.shot().requests.last(); assertTrue(bad.bad); assertEquals("brak odpowiedzi", NetPanel.response(bad)); assertTrue("ani jednego bajtu" in bad.why); dead.close()

        val a = Robolectric.buildActivity(AnalysisActivity::class.java).setup().get(); settle()
        views(a.window.decorView).filterIsInstance<android.widget.Button>().first { it.text == "Zapytania" }.performClick(); settle()
        val d = ShadowDialog.getLatestDialog().window!!.decorView; assertTrue(texts(d), "brak odpowiedzi" in texts(d) && "kod 200 po" in texts(d) && "nieudane: 1" in texts(d))
        views(d).filterIsInstance<StableList>().single().let { it.performItemClick(it.getChildAt(1), 1, 1) }; settle()
        val x = texts(ShadowDialog.getLatestDialog().window!!.decorView); assertTrue(x, "Zapytanie" in x && "Content-Type: video/x-matroska" in x && "40 kB" in x)
    }
    private fun shot(name: String, v: View) { val b = android.graphics.Bitmap.createBitmap(v.width, v.height, android.graphics.Bitmap.Config.ARGB_8888); v.draw(android.graphics.Canvas(b)); val o = java.io.ByteArrayOutputStream(); b.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, o); java.util.Base64.getEncoder().encodeToString(o.toByteArray()).chunked(4000).forEach { println("SHOT $name $it") } }

    @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
    @Test fun shots() {
        val real = System.currentTimeMillis(); var now = real - 30 * 60_000; val t = Traffic { now }; val rnd = java.util.Random(5)
        var r = t.open("film (mkv)", "GET film (mkv), http\nRange: bytes=0-"); r.code = 206; r.wait = 140
        for (n in 0 until 1800) { now += 1000
            val broken = n in 700..760 || n in 1300..1330
            if (!broken) t.got(r, (1_000_000 + rnd.nextInt(600_000)).toLong())
            if (n == 700 || n == 1300) { t.close(r); r.error = "SocketTimeoutException"; val b = t.open("film (mkv)", "GET"); b.error = "SocketTimeoutException"; b.why = "x"; t.close(b) }
            if (n % 90 == 0 && !broken) { t.close(r); r = t.open("film (mkv)", "GET film (mkv), http\nRange: bytes=${n * 1_300_000L}-"); r.code = 206; r.wait = 90L + rnd.nextInt(200); r.answer = "http/1.1 206 Partial Content\nContent-Type: video/x-matroska\nContent-Length: 2147483648"; r.steps = "serwer: DNS 2 ms, połączenie po 41 ms, odpowiedź po 88 ms" }
        }
        Meter::class.java.getDeclaredField("traffic").apply { isAccessible = true }.set(app.meter, t)
        val c = Class.forName("pl.szybkatv.data.Monitor\$Break").declaredConstructors.first().apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST") val recent = Monitor::class.java.getDeclaredField("recent").apply { isAccessible = true }.get(m) as ArrayList<Any>
        for ((s, b) in listOf(700 to Blame.SERVER, 1300 to Blame.INTERNET)) recent += c.newInstance(0L, real - (1800 - s) * 1000L, true).also { x -> x.javaClass.getDeclaredField("ms").apply { isAccessible = true }.set(x, if (s == 700) 60_000L else 30_000L); x.javaClass.getDeclaredField("certain").apply { isAccessible = true }.set(x, Verdict(b, "")) }
        m.begin("Bunt S1 O2", "Moje konto", false); m.ready(); pass(20_000, false); m.failed(HttpError(503, 0)) {}; pass(3_000, true); pass(20_000, false); m.end(); recent.removeAt(recent.size - 1); settle()
        val a = Robolectric.buildActivity(AnalysisActivity::class.java).setup().get(); settle(); shot("analiza", a.window.decorView)
        views(a.window.decorView).filterIsInstance<android.widget.Button>().first { it.text == "Zapytania" }.performClick(); settle(); val d = ShadowDialog.getLatestDialog().window!!.decorView; shot("siec", d)
        views(d).filterIsInstance<StableList>().single().let { it.performItemClick(it.getChildAt(1), 1, 1) }; settle(); shot("zapytanie", ShadowDialog.getLatestDialog().window!!.decorView)
    }
}
