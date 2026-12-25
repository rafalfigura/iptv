package pl.szybkatv.data

import android.content.Context
import android.util.Log
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Names
import pl.szybkatv.core.Search
import pl.szybkatv.core.Xmltv
import java.io.BufferedInputStream
import java.io.File
import java.io.InputStream
import java.util.zip.GZIPInputStream

class Programme(val title: String, val start: Long, val end: Long, val text: String = "") {
    /** What part has already passed. */
    fun part(now: Long) = if (end > start) ((now - start).toFloat() / (end - start)).coerceIn(0f, 1f) else 0f
}

/** TV guide in the database: only stations from the user's playlists, from 3 hours back to 36 hours ahead. */
class Guide(private val context: Context, private val db: Db, private val settings: Settings) {
    /** How many stations have a guide, for the settings screen. */
    fun matched(): Int = db.readableDatabase.rawQuery("SELECT COUNT(DISTINCT key) FROM guide", null).use { it.moveToFirst(); it.getInt(0) }

    /** Addresses in order of importance: the server's own guide, the address from the playlist, and finally the one from settings. */
    private fun urls(): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>()
        for (s in db.sources()) if (s.xtream && !settings.paused(s.id)) out[s.login.xmltv()] = s.userAgent
        db.readableDatabase.rawQuery("SELECT url FROM guideurl", null).use { c -> while (c.moveToNext()) out[c.getString(0)] = "" }
        if (settings.guideUrl.isNotBlank()) out[settings.guideUrl.trim()] = ""
        return out.toList()
    }

    /** Downloads and stores the guide; a source that does not answer keeps its previous data. */
    fun refresh() {
        val started = System.currentTimeMillis()
        val urls = urls()
        val dir = File(context.cacheDir, "guide").apply { deleteRecursively(); mkdirs() }
        var good = 0
        try {
            val stations = stations()
            if (stations.isEmpty()) return
            for ((n, u) in urls.withIndex()) {
                val file = File(dir, "$n")
                try {
                    Net.download(u.first, u.second, file) {}
                    val rows = save(n, file, stations)
                    if (rows > 0) good++
                    Log.i("SzybkaTV", "Program TV $n: $rows pozycji, ${System.currentTimeMillis() - started} ms")
                } catch (e: Vpn.Blocked) { return } catch (e: Halted) { return } catch (e: Exception) {
                    // The address may contain a login, so only the kind of error goes to the log.
                    Log.w("SzybkaTV", "Program TV $n: ${e.javaClass.simpleName}")
                    val s = db.sources().firstOrNull { it.xtream && it.login.xmltv() == u.first }
                    (context as? pl.szybkatv.App)?.errors?.add(Errors.Area.GUIDE, "Nie udało się pobrać programu TV", e, s?.name ?: "dodatkowe źródło", ms = System.currentTimeMillis() - started)
                } finally { file.delete() }
            }
            db.writableDatabase.execSQL("DELETE FROM guide WHERE src>=${urls.size}")
            db.writableDatabase.execSQL("DELETE FROM programme WHERE src>=${urls.size}")
            // After a failed attempt the next one comes in an hour, after a successful one in 12.
            settings.guideAt = if (good > 0) System.currentTimeMillis() else System.currentTimeMillis() - 11 * 3600_000L
        } finally {
            dir.deleteRecursively()
        }
    }

    val isStale get() = System.currentTimeMillis() - settings.guideAt > 12 * 3600_000L

    private class Station(val key: String, val epg: String, val name: String)

    private fun stations(): List<Station> = db.readableDatabase.rawQuery(
        "SELECT key,epg,name FROM item WHERE kind=${Kind.LIVE}", null
    ).use { c -> List(c.count) { c.moveToNext(); Station(c.getString(0), Xmltv.id(c.getString(1)), Xmltv.match(c.getString(2))) } }

    private fun save(src: Int, file: File, stations: List<Station>): Int {
        val byId = stations.filter { it.epg.isNotEmpty() }.groupBy { it.epg }
        val byName = stations.filter { it.name.length > 1 }.groupBy { it.name }
        val used = HashSet<String>()
        val from = System.currentTimeMillis() - 3 * 3600_000L
        val to = System.currentTimeMillis() + 36 * 3600_000L
        var n = 0
        val sql = db.writableDatabase
        sql.beginTransactionNonExclusive()
        try {
            sql.execSQL("DELETE FROM guide WHERE src=$src")
            sql.execSQL("DELETE FROM programme WHERE src=$src")
            // A matching identifier is more certain than a matching name, so it overwrites it.
            val exact = sql.compileStatement("INSERT OR REPLACE INTO guide VALUES(?,?,?)")
            val loose = sql.compileStatement("INSERT OR IGNORE INTO guide VALUES(?,?,?)")
            val ins = sql.compileStatement("INSERT INTO programme VALUES(?,?,?,?,?,?)")
            unzipped(file).use { input ->
                Xmltv.read(input, { id, names ->
                    fun link(s: Station, st: android.database.sqlite.SQLiteStatement) {
                        st.bindString(1, s.key); st.bindLong(2, src.toLong()); st.bindString(3, id); st.executeInsert(); used += id
                    }
                    for (name in (names + id).map(Xmltv::match).distinct()) byName[name]?.forEach { link(it, loose) }
                    byId[Xmltv.id(id)]?.forEach { link(it, exact) }
                }, { id, start, stop -> id in used && start < to && (stop == 0L || stop > from) }) { p ->
                    ins.bindLong(1, src.toLong()); ins.bindString(2, p.channel); ins.bindLong(3, p.start)
                    ins.bindLong(4, if (p.stop > p.start) p.stop else p.start + 3600_000L)
                    ins.bindString(5, p.title); ins.bindString(6, p.text.take(600))
                    ins.executeInsert(); n++
                }
            }
            // An empty source should not hide the next one.
            sql.execSQL("DELETE FROM guide WHERE src=$src AND channel NOT IN (SELECT channel FROM programme WHERE src=$src)")
            sql.setTransactionSuccessful()
        } finally {
            sql.endTransaction()
        }
        return n
    }

    private fun unzipped(file: File): InputStream {
        val s = BufferedInputStream(file.inputStream(), 1 shl 16)
        s.mark(2)
        val gz = s.read() == 0x1F && s.read() == 0x8B
        s.reset()
        return if (gz) GZIPInputStream(s, 1 shl 16) else s
    }

    /** What is on now on the given channels: one query for the whole visible row. */
    fun now(keys: List<String>, at: Long = System.currentTimeMillis()): Map<String, Programme> {
        if (keys.isEmpty()) return emptyMap()
        return db.readableDatabase.rawQuery(
            "SELECT g.key,p.title,p.start,p.stop,p.descr FROM guide g CROSS JOIN programme p ON p.src=g.src AND p.channel=g.channel " +
                "WHERE g.key IN (${keys.joinToString(",") { "?" }}) AND p.start<=$at AND p.start>${at - 24 * 3600_000L} AND p.stop>$at ORDER BY g.src DESC",
            keys.toTypedArray()
        ).use { c ->
            val out = HashMap<String, Programme>()
            while (c.moveToNext()) out[c.getString(0)] = Programme(c.getString(1), c.getLong(2), c.getLong(3), c.getString(4))
            out
        }
    }

    /** The guide for many channels at once, for the visible rows of the grid. */
    fun range(keys: List<String>, from: Long, to: Long): Map<String, List<Programme>> {
        if (keys.isEmpty()) return emptyMap()
        return db.readableDatabase.rawQuery(
            "SELECT g.key,g.src,p.title,p.start,p.stop,p.descr FROM guide g CROSS JOIN programme p ON p.src=g.src AND p.channel=g.channel " +
                "WHERE g.key IN (${keys.joinToString(",") { "?" }}) AND p.start<$to AND p.start>${from - 24 * 3600_000L} AND p.stop>$from ORDER BY g.src,p.start",
            keys.toTypedArray()
        ).use { c ->
            val src = HashMap<String, Int>()
            val out = HashMap<String, ArrayList<Programme>>()
            while (c.moveToNext()) {
                val key = c.getString(0)
                // The most important source that has this channel; mixing two would give overlaps.
                if (src.getOrPut(key) { c.getInt(1) } == c.getInt(1)) out.getOrPut(key) { ArrayList() } += Programme(c.getString(2), c.getLong(3), c.getLong(4), c.getString(5))
            }
            out
        }
    }

    /** Channels that have a guide. */
    fun have(): Set<Long> = db.readableDatabase.rawQuery("SELECT DISTINCT i.id FROM guide g JOIN item i ON i.key=g.key AND i.kind=${Kind.LIVE}", null)
        .use { c -> HashSet<Long>(c.count * 2).also { while (c.moveToNext()) it += c.getLong(0) } }

    /** How far the downloaded guide reaches. */
    fun until(): Long = db.readableDatabase.rawQuery("SELECT MAX(stop) FROM programme", null).use { if (it.moveToFirst()) it.getLong(0) else 0 }

    /** From what is on now to the end of the downloaded guide. */
    fun day(key: String, limit: Int = 40): List<Programme> {
        val at = System.currentTimeMillis()
        return db.readableDatabase.rawQuery(
            "SELECT p.title,p.start,p.stop,p.descr FROM programme p JOIN (SELECT src,channel FROM guide WHERE key=? ORDER BY src LIMIT 1) g " +
                "ON p.src=g.src AND p.channel=g.channel WHERE p.stop>$at ORDER BY p.start LIMIT $limit", arrayOf(key)
        ).use { c -> List(c.count) { c.moveToNext(); Programme(c.getString(0), c.getLong(1), c.getLong(2), c.getString(3)) } }
    }

    private var current = emptyList<Triple<String, String, String>>()
    private var currentAt = 0L

    /** Channels on which something with this title is on now. */
    fun onNow(text: Search.Text, q: Query): List<Pair<Long, String>> {
        val at = System.currentTimeMillis()
        if (at - currentAt > 60_000) {
            current = db.readableDatabase.rawQuery(
                "SELECT g.key,p.title FROM guide g CROSS JOIN programme p ON p.src=g.src AND p.channel=g.channel WHERE p.start<=$at AND p.start>${at - 24 * 3600_000L} AND p.stop>$at", null
            ).use { c -> List(c.count) { c.moveToNext(); Triple(c.getString(0), c.getString(1), Search.foldTitle(Names.norm(c.getString(1)))) } }
            currentAt = at
        }
        val hits = current.filter { Search.score(text, it.third).rank <= Search.ANY }.distinctBy { it.first }
        return hits.asSequence().mapNotNull { (key, title) -> db.idOf(key, Kind.LIVE, q)?.let { it to title } }.take(30).toList()
    }
}
