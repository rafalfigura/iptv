package pl.szybkatv

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import pl.szybkatv.data.Line
import pl.szybkatv.data.Net
import pl.szybkatv.data.Source
import pl.szybkatv.data.Vpn
import pl.szybkatv.ui.Feed
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A real ExoPlayer plays a real film from a server that breaks connections; the film goes through the disk. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class FeedTest {
    private val context = RuntimeEnvironment.getApplication()
    private val dir = File(context.cacheDir, Feed.DIR)
    private val server = ServerSocket(0, 50, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    private val base = "http://127.0.0.1:${server.localPort}"
    private val http = OkHttpClient()
    /** The first byte of every request. */
    private val asked = CopyOnWriteArrayList<Int>()
    /** Each connection breaks after this many bytes. */
    @Volatile private var every = Int.MAX_VALUE
    @Volatile private var vpn = true

    init {
        Net.client = { http }
        thread(isDaemon = true) { try { while (true) { val c = server.accept(); thread(isDaemon = true) { try { c.use {
            val i = c.getInputStream(); val b = StringBuilder()
            while (!b.endsWith("\r\n\r\n")) { val x = i.read(); if (x < 0) throw IOException(); b.append(x.toChar()) }
            val film = file(b.split(' ')[1].substringAfterLast('/')).readBytes()
            val from = Regex("(?i)range: bytes=(\\d+)-").find(b)?.groupValues?.get(1)?.toInt() ?: 0
            asked += from
            val o = c.getOutputStream()
            o.write(("HTTP/1.1 ${if (from > 0) "206 Partial Content\r\nContent-Range: bytes $from-${film.size - 1}/${film.size}" else "200 OK"}\r\nContent-Length: ${film.size - from}\r\n\r\n").toByteArray())
            o.write(film, from, minOf(every, film.size - from)); o.flush()
        } } catch (_: IOException) {} } } } catch (_: IOException) {} }
    }
    private val feed = Feed(Line { http }, dir) { if (!vpn) throw Vpn.Blocked("no VPN") }
    private val account = Source(1, "konto", true, base, "u", "p", "", 0)
    private val p = ExoPlayer.Builder(context).setUsePlatformDiagnostics(false).build()

    @After fun stop() { feed.close(p); feed.forget(); p.release(); server.close(); Net.reserved = null; Net.guard = { throw IOException() } }

    private fun file(name: String) = File("src/test/resources/$name").takeIf { it.exists() } ?: File("app/src/test/resources/$name")
    private fun wait(until: () -> Boolean): Boolean {
        val end = System.nanoTime() + 15_000_000_000
        while (System.nanoTime() < end) { if (until()) return true; shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)); Thread.sleep(5) }
        return until()
    }
    private fun open(name: String) = feed.open(p, "$base/movie/u/p/$name", 0, "", "", account, 1, play = false, film = true)
    private fun loaded() = !p.currentTracks.isEmpty && p.duration != C.TIME_UNSET
    private fun disk() = dir.listFiles().orEmpty().sumOf { it.length() }

    @Test fun aFilmWithBrokenConnectionsLoadsAndThenNeedsNoServer() {
        for (name in listOf("en.mkv", "en.mp4")) {
            every = 5_000; asked.clear()
            open(name)
            assertTrue("$name: ${p.playerError}", wait { loaded() })
            assertTrue(p.isCurrentMediaItemSeekable)
            assertTrue("$name is whole on the disk: ${disk()}, $asked", wait { feed.look(p); feed.reserve >= 0 && disk() >= file(name).length() })
            assertTrue("$asked", asked.size >= 3)
            assertTrue("the bar is light to the end", wait { feed.ready(p) >= p.duration * 9 / 10 })
            val had = asked.size
            // The same film once more, as after an error: everything is there, also without Surfshark.
            vpn = false
            open(name)
            assertTrue("$name from the disk: ${p.playerError}", wait { loaded() })
            assertEquals(had, asked.size)
            vpn = true
        }
    }

    @Test fun anotherFilmAndLeavingCleanTheDisk() {
        open("en.mkv"); assertTrue(wait { loaded() && disk() >= file("en.mkv").length() })
        open("en.mp4"); assertTrue(wait { loaded() && disk() == file("en.mp4").length() })
        feed.close(p); feed.forget()
        assertTrue(wait { disk() == 0L })
        assertFalse(feed.offline(p))
    }

    @Test fun withoutSurfsharkNothingIsAsked() {
        vpn = false
        open("en.mkv")
        assertTrue(wait { p.playerError != null && p.playbackState == Player.STATE_IDLE })
        assertTrue(asked.isEmpty())
    }

    @Test fun channelsDoNotTouchTheDisk() {
        feed.open(p, "$base/live/u/p/en.mkv", 0, "", "", account, 1, play = false)
        assertTrue(wait { loaded() })
        assertEquals(0L, disk())
    }
}
