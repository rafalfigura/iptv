package pl.szybkatv

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import pl.szybkatv.core.Ahead
import pl.szybkatv.core.Origin
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Random
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class AheadTest {
    private val dir: File = Files.createTempDirectory("ahead").toFile()
    private val mb = 1L shl 20
    private val troubles = CopyOnWriteArrayList<IOException>()
    private var free: () -> Long = { 100_000 * mb }
    private var refused = false
    private fun ahead(piece: Long = mb) = Ahead(dir, { free() }, { refused }, { troubles += it }, piece).also { made += it }
    private val made = ArrayList<Ahead>()

    @After fun clean() { made.forEach { it.delete() }; dir.deleteRecursively() }

    /** Every byte follows from its place, so a mix-up is visible at once. */
    private fun byte(at: Long) = (at * 31 + (at shr 8) * 17 + (at shr 16)).toByte()

    private inner class Server(val length: Long, val sized: Boolean = true) : Origin {
        @Volatile var up = true
        /** Breaks every connection after this many bytes. */
        @Volatile var every = Long.MAX_VALUE
        @Volatile var sent = 0L
        @Volatile var hang = false
        @Volatile private var cut = false
        val opened = CopyOnWriteArrayList<Long>()
        private var at = -1L
        private var given = 0L
        override fun open(at: Long): Long {
            check(this.at < 0) { "two connections" }
            cut = false
            opened += at
            if (!up) throw IOException("down")
            this.at = at; given = 0
            return if (sized) length - at else -1
        }
        override fun read(b: ByteArray): Int {
            while (hang && !cut) Thread.sleep(1)
            if (!up || cut || given >= every) throw IOException("cut")
            if (at >= length) return -1
            val n = minOf(b.size.toLong(), length - at, every - given).toInt()
            for (i in 0 until n) b[i] = byte(at + i)
            at += n; given += n; sent += n
            return n
        }
        override fun close() { at = -1 }
        override fun cut() { cut = true }
    }

    private fun Ahead.Reader.take(from: Long, count: Long): Long {
        val b = ByteArray(50_000)
        var at = from
        while (at < from + count) {
            val n = read(b, 0, minOf(b.size.toLong(), from + count - at).toInt())
            if (n < 0) break
            for (i in 0 until n) if (b[i] != byte(at + i)) fail("wrong byte at ${at + i}")
            at += n
        }
        return at - from
    }
    private fun wait(until: () -> Boolean): Boolean {
        val end = System.nanoTime() + 10_000_000_000
        while (System.nanoTime() < end) { if (until()) return true; Thread.sleep(3) }
        return until()
    }
    private fun disk() = dir.listFiles().orEmpty().sumOf { it.length() }

    @Test fun readsTheWholeFilm() {
        val s = Server(5 * mb + 123)
        val r = ahead().start(s)(0)
        assertEquals(s.length, r.open())
        assertEquals(s.length, r.take(0, Long.MAX_VALUE / 2))
        assertEquals(-1, r.read(ByteArray(10), 0, 10))
        assertEquals(listOf(0L), s.opened.toList())
    }

    @Test fun filmWithoutALengthEndsWhereTheServerEnds() {
        val s = Server(2 * mb + 5, sized = false)
        val r = ahead().start(s)(0)
        assertEquals(-1L, r.open())
        assertEquals(s.length, r.take(0, Long.MAX_VALUE / 2))
    }

    @Test fun aBreakIsInvisibleWhileThereIsAReserve() {
        val s = Server(100 * mb)
        val a = ahead(); a.duration = 45 * 60_000L
        val r = a.start(s)(0); r.open()
        assertTrue(wait { a.reserve >= 14 * 60_000 })
        assertTrue(a.holds)
        s.up = false
        assertEquals(20 * mb, r.take(0, 20 * mb))
        assertTrue(wait { troubles.isNotEmpty() && s.opened.size >= 2 })
        assertEquals("one entry for one break", 1, troubles.size)
        s.up = true
        a.wake()
        assertEquals(80 * mb, r.take(20 * mb, 80 * mb))
    }

    @Test fun withoutAReserveThePlayerLearnsAndGoesOnLater() {
        val s = Server(3 * mb).apply { up = false }
        val a = ahead()
        val go = a.start(s)
        assertFalse(a.holds)
        try { go(0).open(); fail() } catch (e: IOException) { assertEquals("down", e.message) }
        s.up = true
        val from = System.nanoTime()
        val r = go(0); assertEquals(s.length, r.open()); assertEquals(s.length, r.take(0, s.length))
        assertTrue("does not wait for the pause after a failure", System.nanoTime() - from < 900_000_000)
        assertTrue(troubles.isEmpty())
    }

    @Test fun aServerThatKeepsCuttingStillGivesAWholeFilm() {
        val s = Server(6 * mb).apply { every = 700_000 }
        val go = ahead().start(s)
        var at = 0L
        var r = go(0)
        while (at < s.length) try { r = go(at); r.open(); while (true) { val n = r.take(at, 100_000); at += n; if (n == 0L) break } } catch (e: IOException) { }
        assertEquals(s.length, at)
    }

    @Test fun seekingBreaksABusyConnectionAndGoingBackAsksNobody() {
        val s = Server(200 * mb)
        val a = ahead(); a.duration = 90 * 60_000L
        val go = a.start(s)
        val r = go(0); r.open(); r.take(0, mb); r.close()
        assertTrue(wait { s.sent >= 33 * mb })
        s.hang = true
        go(1).apply { open(); take(1, 2 * mb); close() } // moves on, so the download asks for more and hangs
        Thread.sleep(50)
        s.hang = false
        val far = go(150 * mb)
        far.open(); assertEquals(mb, far.take(150 * mb, mb)); far.close()
        assertEquals(listOf(0L, 150 * mb), s.opened.toList())
        assertTrue(wait { s.sent >= 60 * mb })
        s.up = false
        val back = go(5 * mb); back.open(); assertEquals(20 * mb, back.take(5 * mb, 20 * mb))
        assertTrue(troubles.size <= 1)
    }

    @Test fun aHangingServerDoesNotHoldUpSeeking() {
        val s = Server(100 * mb)
        val a = ahead()
        val go = a.start(s)
        val r = go(0); r.open(); r.take(0, mb); r.close()
        assertTrue(wait { s.sent >= 64 * mb })
        s.hang = true
        go(3 * mb).apply { open(); take(3 * mb, mb); close() }
        Thread.sleep(50)
        val t = Thread { Thread.sleep(300); s.hang = false }.apply { start() }
        val far = go(90 * mb); far.open(); assertEquals(mb, far.take(90 * mb, mb))
        t.join()
        assertTrue("breaking on purpose is not a failure", troubles.isEmpty())
    }

    @Test fun downloadsOnlyFifteenMinutesAhead() {
        val s = Server(200 * mb)
        val a = ahead(); a.duration = 75 * 60_000L // 15 min = 40 MB
        val r = a.start(s)(0); r.open()
        assertTrue(wait { s.sent >= 40 * mb }); Thread.sleep(100)
        assertTrue("${s.sent}", s.sent <= 41 * mb)
        assertTrue(a.reserve in 14 * 60_000L..16 * 60_000L)
        r.take(0, 10 * mb)
        assertTrue(wait { s.sent >= 50 * mb }); Thread.sleep(100)
        assertTrue(s.sent <= 51 * mb)
        assertEquals(1, s.opened.size)
    }

    @Test fun aSmallDiskHoldsLessButTheFilmGoesOn() {
        free = { 1_000_000_000L + 40 * mb - disk() }
        val s = Server(150 * mb)
        val a = ahead(); a.duration = 15 * 60_000L // everything would like to be ahead
        val r = a.start(s)(0); r.open()
        var most = 0L
        for (i in 0 until 150) { assertEquals(mb, r.take(i * mb, mb)); most = maxOf(most, disk()) }
        assertTrue("$most", most <= 41 * mb)
        assertEquals("the connection waits for room and does not break", 1, s.opened.size)
    }

    @Test fun aDiskThatRefusesIsReported() {
        val s = Server(3 * mb)
        val a = ahead()
        dir.deleteRecursively(); dir.writeText("not a directory")
        try { a.start(s)(0).apply { open(); take(0, mb) }; fail() } catch (e: IOException) { }
        assertTrue(a.broken)
    }

    @Test fun aCacheCleanedByTheSystemIsDownloadedAgain() {
        val s = Server(10 * mb)
        val a = ahead()
        val go = a.start(s)
        val r = go(0); r.open()
        assertTrue(wait { s.sent == s.length }); Thread.sleep(50)
        dir.listFiles()!!.forEach { it.delete() }
        assertEquals(s.length, r.take(0, s.length))
    }

    @Test fun afterARefusalNobodyAsksUntilThePlayerNeedsIt() {
        val s = Server(100 * mb)
        val a = ahead(); a.duration = 45 * 60_000L
        val go = a.start(s)
        val r = go(0); r.open(); assertTrue(wait { s.sent >= 33 * mb })
        refused = true; s.up = false
        r.take(0, 5 * mb)
        assertTrue(wait { troubles.size == 1 })
        val had = s.opened.size
        Thread.sleep(2_500)
        assertEquals(had, s.opened.size)
        s.up = true
        assertEquals(95 * mb, r.take(5 * mb, 95 * mb))
    }

    @Test fun anotherFileIsNeverMixedIn() {
        val a = ahead()
        val first = Server(100 * mb).apply { every = 3 * mb }
        val r = a.start(first)(0); r.open(); r.take(0, 2 * mb)
        a.stop()
        try { r.read(ByteArray(1), 0, 1); fail() } catch (e: IOException) { }
        val go = a.start(Server(70 * mb))
        try { go(50 * mb).apply { open(); take(50 * mb, mb) }; fail() } catch (e: IOException) { }
        assertEquals(70 * mb, go(0).open())
    }

    @Test fun reopeningUsesWhatIsOnTheDiskAndDeletingLeavesNothing() {
        val a = ahead()
        val s = Server(10 * mb)
        a.start(s)(0).apply { open(); assertTrue(wait { s.sent == s.length }); close() }
        Thread.sleep(50)
        val dead = Server(10 * mb).apply { up = false }
        val r = a.start(dead)(mb); r.open(); assertEquals(9 * mb, r.take(mb, 9 * mb))
        assertTrue(dead.opened.isEmpty())
        a.delete()
        assertTrue(wait { dir.listFiles().orEmpty().isEmpty() })
    }

    @Test fun randomSeekingWithBreaksAlwaysGivesTheRightBytes() {
        for (seed in 1L..12L) {
            val x = Random(seed)
            free = { 1_000_000_000L + 45 * mb - disk() }
            val s = Server(80 * mb + x.nextInt(1000)).apply { every = 300_000L + x.nextInt(9_000_000) }
            val a = ahead(200_000L + x.nextInt(2_000_000))
            if (x.nextBoolean()) a.duration = 30 * 60_000L
            val go = a.start(s)
            repeat(60) {
                val at = if (x.nextInt(3) == 0) x.nextInt(80).toLong() * mb else (x.nextDouble() * s.length).toLong()
                val want = 1L + x.nextInt(3_000_000)
                var got = 0L
                val r = go(at + got)
                for (attempt in 1..30) try { val q = go(at + got); q.open(); got += q.take(at + got, minOf(want - got, 100_000L)); q.close(); if (got >= want || at + got >= s.length) break } catch (e: IOException) { }
                r.close()
                if (x.nextInt(6) == 0) Thread.sleep(x.nextInt(30).toLong())
            }
            a.delete(); assertTrue(wait { disk() == 0L })
        }
    }
}
