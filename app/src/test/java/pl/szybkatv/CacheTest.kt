package pl.szybkatv

import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import pl.szybkatv.core.*
import pl.szybkatv.data.Tmdb
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class CacheTest {
    private val dir = File.createTempFile("cache", "").apply { delete() }
    private var time = 1_700_000_000_000L
    private fun cache(limit: Long = 1000) = DiskCache(dir, { limit }, { time })
    private fun disk() = dir.listFiles().orEmpty().sumOf { it.length() }

    @After fun clean() { dir.deleteRecursively() }

    @Test fun limitAndEvictionOrder() {
        val c = cache()
        for (n in 0 until 10) { time += 1000; c.put("k$n", ByteArray(100), 1000 * DiskCache.DAY) }
        assertEquals(1000L, disk())
        time += 1000; assertNotNull(c.get("k0"))
        time += 1000; c.put("new", ByteArray(100), DiskCache.DAY)
        // Up to 90% including the new entry; the longest unused ones go first, and k0 has just been used.
        assertEquals(900L, disk()); assertEquals(900L, c.used())
        assertNull(c.get("k1")); assertNull(c.get("k2")); assertNotNull(c.get("k3")); assertNotNull(c.get("k0")); assertNotNull(c.get("new"))
        c.put("huge", ByteArray(2000), DiskCache.DAY); assertNull(c.get("huge"))
        repeat(200) { time += 10; c.put("x$it", ByteArray(37), DiskCache.DAY); assertTrue(disk() <= 1000) }
        // After a restart the state is read from disk.
        assertEquals(disk(), cache().used())
    }

    @Test fun validity() {
        val c = cache()
        c.put("a", "x".toByteArray(), DiskCache.DAY)
        assertTrue(c.get("a")!!.fresh)
        time += DiskCache.DAY + 1; assertFalse(c.get("a")!!.fresh)
        time += 180 * DiskCache.DAY; assertNull(c.get("a")); assertEquals(0L, disk())
    }

    @Test fun brokenEntryIsMissing() {
        cache().put("a", ByteArray(50), DiskCache.DAY)
        dir.listFiles()!![0].writeBytes(ByteArray(10)); File(dir, "tmpabc").writeBytes(ByteArray(5))
        val c = cache()
        assertNull(c.get("a")); assertEquals(0L, disk())
    }

    @Test fun lessSpaceMeansSmallerLimit() {
        val g = 1_000_000_000L
        assertEquals(g, DiskCache.limitFor(0, 5 * g)); assertEquals(500_000_000L, DiskCache.limitFor(0, 1_500_000_000L))
        assertEquals(700_000_000L, DiskCache.limitFor(200_000_000L, 1_500_000_000L)); assertEquals(0L, DiskCache.limitFor(0, 900_000_000L))
    }

    @Test fun keysAreStableAndClean() {
        val a = Tmdb.key("/search/movie", linkedMapOf("query" to "Zażółć", "language" to "pl-PL"))
        assertEquals(a, Tmdb.key("/search/movie", linkedMapOf("language" to "pl-PL", "query" to "Zażółć")))
        assertFalse(a.contains("token", true) || a.contains("bearer", true) || a.contains("api_key", true))
        cache().put(a, "x".toByteArray(), DiskCache.DAY)
        assertTrue(dir.listFiles()!![0].name.matches(Regex("[0-9a-f]{40}-\\d+-\\d+-1")))
    }

    @Test fun sameQuestionsGoOnce() {
        val c = Coalescer<String>(); val calls = AtomicInteger(); val gate = CountDownLatch(1)
        val out = java.util.Collections.synchronizedList(ArrayList<String>())
        val all = List(8) { thread { out += c.run("k") { calls.incrementAndGet(); gate.await(); "ok" } } }
        while (all.count { it.state == Thread.State.WAITING } < 8) Thread.sleep(5)
        gate.countDown(); all.forEach { it.join() }
        assertEquals(1, calls.get()); assertEquals(List(8) { "ok" }, out.toList())
        assertEquals("again", c.run("k") { "again" })
    }
}
