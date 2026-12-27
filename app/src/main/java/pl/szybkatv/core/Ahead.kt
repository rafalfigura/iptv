package pl.szybkatv.core

import pl.szybkatv.R
import pl.szybkatv.tr
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.TreeMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** Where a film is downloaded from, over one connection at a time. Everything but [cut] is called from one thread. */
interface Origin {
    /** Connects from the given byte; returns how many bytes are left, or -1 when the server does not say. */
    fun open(at: Long): Long
    /** -1 at the end. */
    fun read(b: ByteArray): Int
    fun close()
    /** Breaks [open] or [read] in progress, from any thread and without waiting. */
    fun cut()
}

/**
 * The part of a film downloaded ahead of the viewer. One thread fills files on the disk, and the player reads from them,
 * so a break in the connection reaches the player only when the reserve runs out. Parts already watched stay as long as there is room.
 */
class Ahead(
    private val dir: File,
    /** Free space on the disk in bytes. */
    private val free: () -> Long,
    /** An error after which asking again by itself makes no sense or could throw another device out of the account. */
    private val refusal: (IOException) -> Boolean = { false },
    /** The first failure in a row that the viewer has not noticed thanks to the reserve. */
    private val trouble: (IOException) -> Unit = {},
    private val piece: Long = 8L shl 20,
) {
    private class Piece(val start: Long, val file: File) {
        var length = 0L
        val end get() = start + length
    }

    private val lock = ReentrantLock()
    private val change = lock.newCondition()

    /** Everything below only with the lock held. */
    private val pieces = TreeMap<Long, Piece>()
    private var used = 0L
    /** The length of the film; -1 when not known. */
    private var length = -1L
    /** The server has answered at least once, so it is known whether there is a length. */
    private var met = false
    /** The place the player reads next. */
    private var want = 0L
    private var hungry = false
    /** For the player, when it has nothing more to read. */
    private var error: IOException? = null
    private var generation = 0
    private var loader: Loader? = null

    /** The disk refused to write; the film can only be played straight from the server. */
    @Volatile var broken = false
        private set
    /** The length in ms, once the player knows it; tells how many bytes [TIME] is. */
    @Volatile var duration = 0L
        set(ms) { if (ms > 0 && ms != field) { field = ms; lock.withLock { change.signalAll() } } }

    /** How many ms are ready after the place being read; -1 when not known. */
    val reserve: Long get() = lock.withLock { if (duration <= 0 || length <= 0) -1 else ((covered(want) - want).toDouble() / length * duration).toLong() }

    /** Whether the player can go on without the network: there is a reserve, or the film is on the disk to its end. */
    val holds: Boolean get() = lock.withLock { !broken && length > 0 && (covered(want) > want || want >= length) }

    /** Starts downloading; what is already on the disk is used. Gives the player's way to read from a place; after [stop] it only throws. */
    fun start(origin: Origin): (Long) -> Reader = lock.withLock {
        stop()
        hungry = false; error = null
        val l = Loader(origin)
        loader = l
        l.start()
        return { at -> Reader(l, at) }
    }

    fun stop() = lock.withLock {
        val l = loader ?: return@withLock
        loader = null
        l.stopped = true
        l.origin.cut()
        change.signalAll()
    }

    /** Stops and removes everything from the disk. */
    fun delete() = lock.withLock {
        stop()
        pieces.values.forEach { it.file.delete() }
        pieces.clear(); used = 0
    }

    /** The network is back: no reason to wait for the next attempt. */
    fun wake() = lock.withLock { loader?.pausedUntil = null; change.signalAll() }

    /** The end of what is on the disk without a gap from [from]. */
    private fun covered(from: Long): Long {
        var at = from
        while (true) at = holding(at)?.end ?: return at
    }

    /** The piece with this place. Pieces overlap a little where a download went through a small part that was already there. */
    private fun holding(at: Long): Piece? {
        var p = pieces.floorEntry(at)
        repeat(4) {
            val e = p ?: return null
            if (e.value.end > at) return e.value
            p = pieces.lowerEntry(e.key)
        }
        return null
    }

    private fun window(): Long {
        val ms = duration
        return if (ms > 0 && length > 0) maxOf(LEAST, (length.toDouble() / ms * TIME).toLong()) else UNKNOWN
    }

    private fun drop(p: Piece) { pieces.remove(p.start); used -= p.length; p.file.delete() }

    /** Makes room for one more piece: first what was watched longest ago, then what lies beyond a gap. */
    private fun room(): Boolean {
        val budget = minOf(MOST, used + free() - SPARE)
        val behind = want - minOf(BEHIND, budget / 8)
        while (used + piece > budget) {
            val first = pieces.firstEntry()?.value ?: return false
            val last = pieces.lastEntry().value
            drop(if (first.end <= behind) first else if (last.start > covered(want)) last else return false)
        }
        return true
    }

    internal inner class Loader(val origin: Origin) : Thread("ahead") {
        @Volatile var stopped = false
        /** The place the connection is at or is being opened from; -1 without a connection. */
        var at = -1L
        /** After a failure: when to try again; null = at once. */
        var pausedUntil: Long? = null
        private var failures = 0
        private var out: RandomAccessFile? = null
        private var into: Piece? = null

        init { isDaemon = true }

        /** Reading through a small gap or a small part that is already there is faster than a new connection. */
        fun near(goal: Long) = at >= 0 && goal - at in 0..NEAR

        override fun run() {
            val buf = ByteArray(1 shl 16)
            try {
                while (true) {
                    var mine = 0
                    var fresh = false
                    // Null when the rest of the film is on the disk and the connection is no longer needed.
                    val goal = lock.withLock { next()?.also { mine = generation; fresh = !near(it); if (fresh) at = it } } ?: if (stopped) return else {
                        origin.close()
                        lock.withLock { at = -1 }
                        continue
                    }
                    try {
                        if (fresh) connect(goal)
                        val n = origin.read(buf)
                        if (n < 0) { if (!ended()) throw IOException(tr(R.string.ended_early)) }
                        else if (n > 0) store(buf, n)
                    } catch (e: Disk) { return fail(e) }
                    catch (e: IOException) { failed(e, mine) }
                    catch (e: RuntimeException) { failed(IOException(e), mine) }
                }
            } finally {
                try { out?.close() } catch (_: IOException) {}
                origin.close()
            }
        }

        /** Waits until there is something to download; null when stopped or when the connection can be closed. */
        private fun next(): Long? {
            while (true) {
                if (stopped) return null
                val goal = covered(want)
                if (length in 0..goal) { if (at >= 0) return null; change.await(); continue }
                if (goal - want >= window()) { change.await(); continue }
                val pause = pausedUntil
                if (pause != null) {
                    val left = pause - System.nanoTime()
                    if (left > 0) { change.awaitNanos(left); continue }
                    pausedUntil = null
                }
                // The disk is full: wait until the player moves on.
                if (into?.let { it.end == at && it.length < piece } != true && !room()) { change.await(500, TimeUnit.MILLISECONDS); continue }
                return goal
            }
        }

        private fun connect(goal: Long) {
            origin.close()
            val left = origin.open(goal)
            lock.withLock {
                val whole = if (left < 0) -1 else goal + left
                if (met && whole >= 0 && length >= 0 && whole != length) {
                    // Another file, or a page with a message instead of the film. The player may start over with it, but never mix the two.
                    if (hungry) { pieces.values.toList().forEach(::drop); met = false; length = -1 }
                    throw IOException(tr(R.string.other_file))
                }
                met = true
                if (whole >= 0) length = whole
                change.signalAll()
            }
        }

        /** Whether the end of the connection is the end of the film. */
        private fun ended(): Boolean = lock.withLock {
            if (length < 0) length = at
            change.signalAll()
            at >= length
        }

        private fun store(buf: ByteArray, n: Int) {
            var p = into
            try {
                if (p == null || p.end != at || p.length >= piece) {
                    out?.close(); out = null
                    dir.mkdirs()
                    p = Piece(at, File(dir, "$RUN-${number.incrementAndGet()}")).also { into = it }
                    out = RandomAccessFile(p.file, "rw")
                }
                out!!.write(buf, 0, n)
            } catch (e: IOException) { p?.file?.takeIf { p.length == 0L }?.delete(); throw Disk(e) }
            lock.withLock {
                if (stopped) { if (p.length == 0L) p.file.delete(); return }
                // Dropped in the meantime, so the data has nowhere to go.
                if (p.length > 0 && pieces[p.start] !== p) { into = null; at = -1; return }
                if (p.length == 0L) pieces.put(p.start, p)?.let { used -= it.length; it.file.delete() }
                p.length += n; used += n; at += n
                if (p.length >= STEADY) failures = 0
                while (true) drop(pieces.higherEntry(p.start)?.value?.takeIf { it.end <= p.end } ?: break)
                change.signalAll()
            }
        }

        private fun failed(e: IOException, mine: Int) {
            origin.close()
            val quiet = lock.withLock {
                at = -1
                // Broken on purpose, because the player went elsewhere.
                if (stopped || mine != generation) return
                failures++
                pausedUntil = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(if (refusal(e)) NEVER else PAUSES[minOf(failures, PAUSES.size) - 1])
                if (hungry) { error = e; change.signalAll() }
                failures == 1 && !hungry
            }
            if (quiet) trouble(e)
        }

        private fun fail(e: Disk) = lock.withLock { if (!stopped) { broken = true; error = e; change.signalAll() } }
    }

    private class Disk(e: IOException) : IOException(tr(R.string.disk_write_failed), e)

    inner class Reader internal constructor(private val mine: Loader, private var at: Long) {
        private var file: RandomAccessFile? = null
        private var open: Piece? = null

        /** The length of the film or -1; waits for the first answer of the server. */
        fun open(): Long = lock.withLock {
            check()
            want = at
            error = if (broken) error else null
            generation++
            val goal = covered(at)
            // The player waits for this place, so a connection busy with another one is broken at once.
            if (goal == at && mine.at >= 0 && !mine.near(goal)) mine.origin.cut()
            change.signalAll()
            await { met }
            length
        }

        /** Like a stream: -1 at the end. Waits when the place is not there yet. */
        fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            while (true) {
                var n = 0
                val p = lock.withLock {
                    check()
                    await { covered(at) > at || length in 0..at }
                    if (covered(at) == at) return -1
                    holding(at)!!.also { n = minOf(len.toLong(), it.end - at).toInt() }
                }
                val got = try {
                    if (open !== p) { close(); file = RandomAccessFile(p.file, "r"); open = p }
                    file!!.run { seek(at - p.start); read(b, off, n) }
                } catch (e: IOException) { -1 }
                if (got <= 0) {
                    // The system cleaned the cache; the piece is downloaded again.
                    close()
                    lock.withLock { if (pieces[p.start] === p) drop(p) }
                    continue
                }
                at += got
                lock.withLock { check(); want = at; change.signalAll() }
                return got
            }
        }

        fun close() {
            try { file?.close() } catch (_: IOException) {}
            file = null; open = null
        }

        private fun check() { if (mine.stopped) throw IOException(tr(R.string.stream_closed)) }

        private inline fun await(ready: () -> Boolean) {
            if (ready()) return
            hungry = true
            // Somebody is waiting now, so the pause after a failure ends.
            mine.pausedUntil = null
            change.signalAll()
            try {
                while (!ready()) {
                    error?.let { throw it }
                    try { change.await() } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException() }
                    check()
                }
            } finally { hungry = false; if (!broken) error = null }
        }
    }

    companion object {
        /** How much of a film is downloaded ahead. */
        const val TIME = 15 * 60_000L
        /** At least this much, and as much until the length is known. */
        private const val LEAST = 32L shl 20
        private const val UNKNOWN = 64L shl 20
        /** Never more than this on the disk; enough for 15 minutes at 25 Mb/s. */
        private const val MOST = 3_000_000_000L
        /** This much always stays free for the system and other apps. */
        private const val SPARE = 1_000_000_000L
        private const val BEHIND = 32L shl 20
        private const val NEAR = 512L shl 10
        /** After this much without a break the pauses between attempts start from the shortest again. */
        private const val STEADY = 4L shl 20
        private val PAUSES = longArrayOf(1_000, 2_000, 5_000, 10_000, 20_000, 30_000)
        private const val NEVER = 24 * 3600_000L

        /** Files of this run of the app; others were left by one that did not end properly. */
        private val RUN = java.lang.Long.toString(System.currentTimeMillis(), 36)
        private val number = AtomicInteger()

        /** With too little space the film plays straight from the server. */
        fun fits(free: Long) = free - SPARE >= 128L shl 20

        fun sweep(dir: File) { dir.listFiles().orEmpty().forEach { if (!it.name.startsWith("$RUN-")) it.delete() } }
    }
}
