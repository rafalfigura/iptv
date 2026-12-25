package pl.szybkatv.core

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * A disk cache with a hard size limit. The file name carries the key hash, the time of writing,
 * the lifetime and the length, so a broken write is visible at once. The file's modification time is its last use.
 */
class DiskCache(
    private val dir: File, private val limit: () -> Long, private val now: () -> Long = System::currentTimeMillis,
) {
    private class Entry(val file: File, val saved: Long, val ttl: Long, val length: Long, @Volatile var used: Long)
    class Hit(val bytes: ByteArray, val fresh: Boolean)

    private val entries = HashMap<String, Entry>()
    var size = 0L
        private set
    private var loaded = false

    private fun load() {
        if (loaded) return
        loaded = true
        dir.mkdirs()
        for (f in dir.listFiles().orEmpty()) {
            val p = f.name.split('-')
            val saved = p.getOrNull(1)?.toLongOrNull(); val ttl = p.getOrNull(2)?.toLongOrNull(); val len = p.getOrNull(3)?.toLongOrNull()
            if (p.size != 4 || saved == null || ttl == null || len == null || f.length() != len) { f.delete(); continue }
            entries.put(p[0], Entry(f, saved, ttl, len, f.lastModified()))?.let { drop(it) }
            size += len
        }
    }

    private fun drop(e: Entry) { if (e.file.delete() || !e.file.exists()) size -= e.length }

    /** An expired hit has fresh=false: useful only when the server does not answer. */
    @Synchronized fun get(key: String): Hit? {
        load()
        val id = hash(key)
        val e = entries[id] ?: return null
        val age = now() - e.saved
        if (age > KEEP) { remove(key); return null }
        val bytes = try { e.file.readBytes() } catch (x: IOException) { remove(key); return null }
        if (bytes.size.toLong() != e.length) { remove(key); return null }
        e.used = now()
        e.file.setLastModified(e.used)
        return Hit(bytes, age <= e.ttl)
    }

    @Synchronized fun put(key: String, bytes: ByteArray, ttl: Long) {
        load()
        val max = limit()
        if (bytes.isEmpty() || bytes.size > max) return
        // Space is made before writing, so that the limit is not exceeded even for a moment.
        if (size + bytes.size > max) trim((max * 9 / 10 - bytes.size).coerceAtLeast(0))
        val id = hash(key)
        val at = now()
        val file = File(dir, "$id-$at-$ttl-${bytes.size}")
        val tmp = File(dir, "tmp$id")
        try {
            tmp.writeBytes(bytes)
            val old = entries.remove(id)
            old?.let(::drop)
            if (!tmp.renameTo(file)) throw IOException("rename")
            file.setLastModified(at)
            entries[id] = Entry(file, at, ttl, bytes.size.toLong(), at)
            size += bytes.size
        } catch (e: IOException) {
            tmp.delete()
        }
    }

    @Synchronized fun remove(key: String) { load(); entries.remove(hash(key))?.let(::drop) }

    @Synchronized fun clear() {
        load(); entries.clear(); size = 0
        dir.listFiles().orEmpty().forEach { it.delete() }
    }

    @Synchronized fun used(): Long { load(); return size }

    private fun trim(target: Long) {
        for ((id, e) in entries.entries.sortedBy { it.value.used }.map { it.key to it.value }) {
            if (size <= target) return
            entries.remove(id); drop(e)
        }
    }

    companion object {
        const val DAY = 24 * 3600_000L
        /** TMDB terms do not allow keeping data for longer than half a year. */
        const val KEEP = 180 * DAY
        const val MAX = 1_000_000_000L

        /** Below 2 GB of free space the limit shrinks, so that 1 GB always stays free. */
        fun limitFor(used: Long, free: Long) =
            if (free >= 2_000_000_000L) MAX else (used + free - 1_000_000_000L).coerceIn(0, MAX)

        fun hash(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }.take(40)
    }
}

/** Simultaneous questions about the same thing wait for one answer. */
class Coalescer<T> {
    private class Slot<T> { var done = false; var value: T? = null; var error: Exception? = null }
    private val running = HashMap<String, Slot<T>>()

    fun run(key: String, block: () -> T): T {
        var mine = false
        val slot = synchronized(running) { running.getOrPut(key) { mine = true; Slot() } }
        if (!mine) synchronized(slot) {
            @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
            while (!slot.done) (slot as Object).wait()
            slot.error?.let { throw it }
            @Suppress("UNCHECKED_CAST")
            return slot.value as T
        }
        try { return block().also { slot.value = it } }
        catch (e: Exception) { slot.error = e; throw e }
        finally {
            synchronized(running) { running.remove(key) }
            @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
            synchronized(slot) { slot.done = true; (slot as Object).notifyAll() }
        }
    }
}
