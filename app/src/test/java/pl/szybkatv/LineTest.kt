package pl.szybkatv

import android.os.Looper
import androidx.media3.exoplayer.ExoPlayer
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import pl.szybkatv.data.Account
import pl.szybkatv.data.Halted
import pl.szybkatv.data.Line
import pl.szybkatv.data.Net
import pl.szybkatv.data.Source
import pl.szybkatv.ui.Feed
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** A real ExoPlayer and a fake server that counts connections open at the same moment. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class LineTest {
    private val here = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val open = CopyOnWriteArrayList<Socket>()
    private val most = AtomicInteger()
    private val total = AtomicInteger()
    private val streams = AtomicInteger()

    /** An endless stream, a redirect like on real servers, HLS and the account answer. */
    private inner class Fake(private val edge: Fake? = null) : AutoCloseable {
        val s = ServerSocket(0, 50, here)
        val base get() = "http://127.0.0.1:${s.localPort}"
        init { thread(isDaemon = true) { try { while (true) { val c = s.accept(); enter(c); thread(isDaemon = true) { serve(c) } } } catch (_: IOException) {} } }

        /** A close by the client shows when reading; [serve] watches the request bytes, so an end marker is enough here. */
        private fun enter(c: Socket) {
            total.incrementAndGet()
            open.removeAll { gone(it) }
            open += c
            most.accumulateAndGet(open.size, ::maxOf)
        }
        private fun gone(c: Socket): Boolean = c.isClosed || synchronized(c) {
            try { c.soTimeout = 1; c.getInputStream().read() < 0 } catch (e: SocketTimeoutException) { false } catch (e: IOException) { true } finally { try { c.soTimeout = 0 } catch (_: IOException) {} }
        }

        private fun serve(c: Socket) = try {
            val path = synchronized(c) {
                val i = c.getInputStream(); val b = StringBuilder()
                while (!b.endsWith("\r\n\r\n")) { val x = i.read(); if (x < 0) throw IOException(); b.append(x.toChar()) }
                b.split(' ')[1]
            }
            val o = c.getOutputStream()
            fun head(code: String, more: String) = o.write("HTTP/1.1 $code\r\n$more\r\n\r\n".toByteArray())
            when {
                edge != null && path.endsWith(".ts") -> head("302 Found", "Location: ${edge.base}$path\r\nContent-Length: 0")
                path.endsWith(".m3u8") -> { val t = "#EXTM3U\n#EXT-X-TARGETDURATION:1\n#EXT-X-MEDIA-SEQUENCE:0\n" + (0..5).joinToString("") { "#EXTINF:1,\n/seg$it.bin\n" }; head("200 OK", "Content-Type: application/x-mpegURL\r\nContent-Length: ${t.length}"); o.write(t.toByteArray()) }
                path.startsWith("/player_api") || path.startsWith("/slow") -> { if (path.startsWith("/slow")) Thread.sleep(10_000); val t = """{"user_info":{"auth":1,"active_cons":"1","max_connections":"1"}}"""; head("200 OK", "Content-Length: ${t.length}"); o.write(t.toByteArray()) }
                else -> {
                    head("200 OK", "Content-Type: video/mp2t")
                    streams.incrementAndGet()
                    val p = ByteArray(188 * 7) { if (it % 188 == 0) 0x47 else if (it % 188 == 1) 0x1F else -1 }
                    while (true) { o.write(p); Thread.sleep(2) }
                }
            }
            Unit
        } catch (_: IOException) { try { c.close() } catch (_: IOException) {} }
        override fun close() { s.close(); open.forEach { it.close() } }
    }

    private val edge = Fake()
    private val fake = Fake(edge)
    private val http = OkHttpClient()
    private val line = Line { http }
    private val feed = Feed(line) {}
    private val account = Source(1, "konto", true, fake.base, "u", "p", "", 0)

    init { Net.guard = {}; Net.client = { http } }

    @After fun stop() { fake.close(); edge.close(); Net.reserved = null; Net.halted = false; Net.guard = { throw IOException() } }

    private fun wait(ms: Long = 8_000, until: () -> Boolean): Boolean {
        val end = System.nanoTime() + ms * 1_000_000
        while (System.nanoTime() < end) { if (until()) return true; shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(5)); Thread.sleep(3) }
        return until()
    }
    private fun player() = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).setUsePlatformDiagnostics(false).build()
    private fun ExoPlayer.channel(n: Int, ext: String = "ts") = feed.open(this, account.login.live("$n", ext), 0, "", "", account, 1, play = true)

    @Test fun twentyFastSwitchesNeverOpenTwoConnections() {
        val p = player()
        val gaps = longArrayOf(0, 5, 20, 60, 150)
        for (n in 1..20) { p.channel(n); val until = System.nanoTime() + gaps[n % 5] * 1_000_000; wait(300) { System.nanoTime() > until } }
        val before = streams.get()
        assertTrue("ostatni kanał gra", wait { streams.get() > 0 && (streams.get() > before || open.any { !it.isClosed }) })
        assertTrue("strumienie naprawdę ruszały: ${streams.get()}", streams.get() >= 4)
        assertEquals("najwięcej połączeń naraz", 1, most.get())
        feed.close(p); p.release()
    }

    @Test fun hlsUsesOneConnectionToo() {
        val p = player()
        for (n in 1..5) { p.channel(n, "m3u8"); val had = total.get(); wait(1_500) { total.get() >= had + 3 } }
        assertTrue(total.get() > 10)
        assertEquals(1, most.get())
        feed.close(p); p.release()
    }

    @Test fun closingIsImmediate() {
        val p = player()
        p.channel(1)
        assertTrue(wait { streams.get() == 1 })
        feed.close(p)
        assertTrue("gniazdo zamknięte bez czekania na odtwarzacz", wait(300) { open.none { !it.isClosed } })
        assertTrue(line.closedWithin(5_000))
        p.release()
    }

    @Test fun nothingElseTalksToTheServerWhilePlaying() {
        val api = account.login.api()
        assertTrue(Net.text(api).contains("active_cons"))
        // After the answer an idle connection remains; the stream must close it first.
        val p = player()
        p.channel(9)
        assertTrue(wait { streams.get() == 1 })
        assertEquals(1, most.get())
        feed.close(p)
        http.connectionPool.evictAll()
        val had = total.get()
        // A running question to the account is interrupted by the start of a stream.
        var error: Throwable? = null
        val t = thread { try { Net.text("${fake.base}/slow") } catch (e: IOException) { error = e } }
        assertTrue(wait { total.get() == had + 1 })
        p.channel(1)
        t.join(3_000)
        assertTrue("$error", error is Halted)
        assertTrue(wait { streams.get() == 2 })
        try { Net.text(api); fail() } catch (_: Halted) {}
        assertEquals(1, most.get())
        feed.close(p); p.release()
        assertTrue("po wyjściu konto znów odpowiada", Net.text(api).contains("active_cons"))
    }

    @Test fun limits() {
        fun of(s: String) = Account.of(JSONObject(s))
        assertEquals(1, of("{}").max); assertFalse(of("{}").full)
        assertEquals(1, of("""{"max_connections":"0"}""").max)
        assertTrue(of("""{"active_cons":"1","max_connections":"1"}""").full)
        assertFalse(of("""{"active_cons":1,"max_connections":2}""").full)
        assertTrue(Account.refusal(403)); assertFalse(Account.limitCode(403)); assertFalse(Account.refusal(404)); assertFalse(Account.refusal(null))
    }
}
