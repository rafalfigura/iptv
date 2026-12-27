package pl.szybkatv.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import pl.szybkatv.R
import pl.szybkatv.core.Airing
import pl.szybkatv.core.Airings
import pl.szybkatv.core.Dictionary
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Names
import pl.szybkatv.core.Search
import pl.szybkatv.core.Showing
import pl.szybkatv.core.Xmltv
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import pl.szybkatv.tr

class Programme(val title: String, val start: Long, val end: Long, val text: String = "") {
    /** What part has already passed. */
    fun part(now: Long) = if (end > start) ((now - start).toFloat() / (end - start)).coerceIn(0f, 1f) else 0f
}

/**
 * The TV guide in a file of its own: it can always be downloaded again, so it does not hold up the main database, and changing it does not close the way back to earlier versions.
 * A title and a description are stored once, however many times they are on: that is most of the size, and search looks through titles only.
 */
class GuideDb(context: Context) : SQLiteOpenHelper(context, "guide.db", null, 1) {
    override fun onConfigure(db: SQLiteDatabase) { db.enableWriteAheadLogging() }
    override fun onCreate(db: SQLiteDatabase) = SCHEMA.forEach(db::execSQL)
    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) {
        for (t in listOf("terms", "fts", "programme", "body", "title", "link", "channel", "source")) db.execSQL("DROP TABLE IF EXISTS $t")
        onCreate(db)
    }
    override fun onDowngrade(db: SQLiteDatabase, from: Int, to: Int) = onUpgrade(db, from, to)

    private companion object {
        val SCHEMA = listOf(
            // The address may contain a login, so only its hash is here. A smaller [ord] is more important.
            "CREATE TABLE source(id INTEGER PRIMARY KEY,hash TEXT NOT NULL UNIQUE,ord INTEGER NOT NULL,at INTEGER NOT NULL DEFAULT 0,tried INTEGER NOT NULL DEFAULT 0)",
            // [last] is where the programme of this channel ends.
            "CREATE TABLE channel(id INTEGER PRIMARY KEY,src INTEGER NOT NULL,last INTEGER NOT NULL)",
            "CREATE INDEX channel_src ON channel(src)",
            "CREATE TABLE link(key TEXT NOT NULL,channel INTEGER NOT NULL,PRIMARY KEY(key,channel)) WITHOUT ROWID",
            "CREATE INDEX link_channel ON link(channel)",
            "CREATE TABLE title(id INTEGER PRIMARY KEY,name TEXT NOT NULL,kind INTEGER NOT NULL,year INTEGER NOT NULL,icon TEXT NOT NULL)",
            "CREATE TABLE body(id INTEGER PRIMARY KEY,text TEXT NOT NULL)",
            "CREATE TABLE programme(channel INTEGER NOT NULL,start INTEGER NOT NULL,stop INTEGER NOT NULL,title INTEGER NOT NULL,body INTEGER NOT NULL,PRIMARY KEY(channel,start)) WITHOUT ROWID",
            "CREATE INDEX programme_title ON programme(title)",
            "CREATE VIRTUAL TABLE fts USING fts4(norm)",
            "CREATE VIRTUAL TABLE terms USING fts4aux(fts)",
        )
    }
}

/** TV guide: only stations from the user's playlists, from 3 hours back to 36 hours ahead, and for channels the viewer can see as far as the guide goes, up to a week. */
class Guide(private val context: Context, private val db: Db, private val settings: Settings) {
    private val store = GuideDb(context)
    /** Grows with every change of the guide. */
    @Volatile private var version = 0

    /** How many channels have a guide, for the settings screen. */
    fun matched(): Int = have().size

    /** Addresses in order of importance: the server's own guide, the address from the playlist, and finally the one from settings. */
    private fun urls(): List<Pair<String, String>> {
        val out = LinkedHashMap<String, String>()
        for (s in db.sources()) if (s.xtream && !settings.paused(s.id)) out[s.login.xmltv()] = s.userAgent
        db.readableDatabase.rawQuery("SELECT url FROM guideurl", null).use { c -> while (c.moveToNext()) out[c.getString(0)] = "" }
        if (settings.guideUrl.isNotBlank()) out[settings.guideUrl.trim()] = ""
        return out.toList()
    }

    private fun hash(url: String) = java.security.MessageDigest.getInstance("SHA-256").digest(url.toByteArray()).take(16).joinToString("") { "%02x".format(it) }

    private class Known(val id: Long, val at: Long, val tried: Long)
    private fun known(): Map<String, Known> = store.readableDatabase.rawQuery("SELECT hash,id,at,tried FROM source", null)
        .use { c -> HashMap<String, Known>().also { while (c.moveToNext()) it[c.getString(0)] = Known(c.getLong(1), c.getLong(2), c.getLong(3)) } }

    /** A source is good for 12 hours; one that failed is asked again after an hour, or after 3 when another one works. */
    private fun due(k: Known?, now: Long, others: Boolean) = k == null || now - k.at !in 0..FRESH && now - k.tried !in 0..(if (others) 3 * HOUR else HOUR)
    private fun due(now: Long = System.currentTimeMillis()): Set<String> {
        val known = known()
        val urls = urls().map { hash(it.first) }
        return urls.filter { h -> due(known[h], now, urls.any { it != h && now - (known[it]?.at ?: 0) in 0..FRESH }) }.toSet()
    }

    /** Also when a source is no longer used, so that its programmes disappear. */
    val isStale: Boolean get() = due().isNotEmpty() || urls().map { hash(it.first) }.let { now -> known().keys.any { it !in now } }

    /** After a playlist is loaded: there may be new channels, so every source is read again. */
    fun expire() { store.writableDatabase.execSQL("UPDATE source SET at=0,tried=0") }

    /** Downloads and stores the sources that are due. One that does not answer keeps its previous data, and after an interruption those already stored are not downloaded again. */
    fun refresh() {
        val started = System.currentTimeMillis()
        val urls = urls()
        val due = due(started)
        val dir = File(context.cacheDir, "guide").apply { deleteRecursively(); mkdirs() }
        val sql = store.writableDatabase
        try {
            val stations = stations()
            if (stations.isEmpty()) return
            val near = db.channelKeys(Home.query(settings).with(Kind.LIVE))
            for ((n, u) in urls.withIndex()) {
                val h = hash(u.first)
                sql.execSQL("INSERT OR IGNORE INTO source(hash,ord) VALUES(?,$n)", arrayOf(h))
                sql.execSQL("UPDATE source SET ord=$n WHERE hash=?", arrayOf(h))
            }
            val all = urls.joinToString(",") { "'${hash(it.first)}'" }
            sql.execSQL("DELETE FROM source WHERE hash NOT IN ($all)")
            for ((n, u) in urls.withIndex()) {
                val h = hash(u.first)
                if (h !in due) continue
                val file = File(dir, "$n")
                try {
                    Net.download(u.first, u.second, file) {}
                    val rows = save(known().getValue(h).id, n, file, stations, near)
                    // An empty file is a failed attempt: it is worth asking again sooner.
                    sql.execSQL("UPDATE source SET tried=${System.currentTimeMillis()}${if (rows >= 0) ",at=${System.currentTimeMillis()}" else ""} WHERE hash=?", arrayOf(h))
                    if (rows >= 0) settings.guideAt = System.currentTimeMillis()
                    Log.i("SzybkaTV", "Program TV $n: $rows pozycji, ${System.currentTimeMillis() - started} ms")
                } catch (e: Vpn.Blocked) { return } catch (e: Halted) { return } catch (e: Exception) {
                    // The address may contain a login, so only the kind of error goes to the log.
                    Log.w("SzybkaTV", "Program TV $n: ${e.javaClass.simpleName}")
                    sql.execSQL("UPDATE source SET tried=${System.currentTimeMillis()} WHERE hash=?", arrayOf(h))
                    val s = db.sources().firstOrNull { it.xtream && it.login.xmltv() == u.first }
                    (context as? pl.szybkatv.App)?.errors?.add(Errors.Area.GUIDE, tr(R.string.guide_download_failed), e, s?.name ?: tr(R.string.extra_source), ms = System.currentTimeMillis() - started)
                } finally { file.delete() }
            }
            sweep(sql)
            if (db.dropOldGuide()) Log.i("SzybkaTV", "Program TV: stara kopia usunięta z głównej bazy")
        } finally {
            dir.deleteRecursively()
        }
    }

    /** Everything or nothing: when [keep] says no to the result, the previous data stays. */
    private inline fun <T> writing(sql: SQLiteDatabase, keep: (T) -> Boolean = { true }, block: () -> T): T {
        sql.beginTransactionNonExclusive()
        try { return block().also { if (keep(it)) sql.setTransactionSuccessful() } } finally { sql.endTransaction(); version++ }
    }

    /** Removes sources that are no longer used, and titles and descriptions nothing refers to. */
    private fun sweep(sql: SQLiteDatabase) = writing(sql) {
        sql.execSQL("DELETE FROM channel WHERE src NOT IN (SELECT id FROM source)")
        sql.execSQL("DELETE FROM programme WHERE channel NOT IN (SELECT id FROM channel)")
        sql.execSQL("DELETE FROM link WHERE channel NOT IN (SELECT id FROM channel)")
        sql.execSQL("DELETE FROM title WHERE id NOT IN (SELECT title FROM programme)")
        sql.execSQL("DELETE FROM fts WHERE docid NOT IN (SELECT id FROM title)")
        sql.execSQL("DELETE FROM body WHERE id NOT IN (SELECT body FROM programme)")
    }

    private class Station(val key: String, val epg: String, val name: String)

    private fun stations(): List<Station> = db.readableDatabase.rawQuery(
        "SELECT key,epg,name FROM item WHERE kind=${Kind.LIVE}", null
    ).use { c -> List(c.count) { c.moveToNext(); Station(c.getString(0), Xmltv.id(c.getString(1)), Xmltv.match(c.getString(2))) } }

    /** A channel being stored: from [after] on, because earlier hours are in a more important source, and up to [until]. */
    private class Channel(val id: Long, val after: Long, val until: Long) { var last = 0L }

    /** What a source says about a title; two different answers mean no answer. */
    private class Fact(var kind: Int, var year: Int, var icon: String) { var unsure = false }

    /** Returns how many programmes were stored, or -1 when the source has nothing for these stations. [near]: channels the viewer can see, stored for a week. */
    private fun save(src: Long, ord: Int, file: File, stations: List<Station>, near: Set<String>): Int {
        val byId = stations.filter { it.epg.isNotEmpty() }.groupBy { it.epg }
        val byName = stations.filter { it.name.length > 1 }.groupBy { it.name }
        val now = System.currentTimeMillis()
        val from = now - 3 * HOUR
        val sql = store.writableDatabase
        return writing(sql, { it >= 0 }) {
            var n = 0; var covered = 0
            // Where the programme of a channel ends in more important sources.
            val ends = HashMap<String, Long>()
            sql.rawQuery("SELECT l.key,MAX(c.last) FROM source s CROSS JOIN channel c ON c.src=s.id CROSS JOIN link l ON l.channel=c.id WHERE s.ord<$ord GROUP BY l.key", null)
                .use { c -> while (c.moveToNext()) ends[c.getString(0)] = c.getLong(1) }
            sql.execSQL("DELETE FROM programme WHERE channel IN (SELECT id FROM channel WHERE src=$src)")
            sql.execSQL("DELETE FROM link WHERE channel IN (SELECT id FROM channel WHERE src=$src)")
            sql.execSQL("DELETE FROM channel WHERE src=$src")
            fun max(table: String) = sql.compileStatement("SELECT IFNULL(MAX(id),0) FROM $table").use { it.simpleQueryForLong() }
            var titleId = max("title"); var channelId = max("channel")
            val facts = HashMap<String, Fact>()
            fun learn(name: String, kind: Int, year: Int, icon: String) {
                if (kind == Airings.UNKNOWN && icon.isEmpty()) return
                val f = facts.getOrPut(name) { Fact(kind, year, icon) }
                if (kind != Airings.UNKNOWN) { if (f.kind == Airings.UNKNOWN) { f.kind = kind; f.year = year } else if (f.kind != kind || f.year != year) f.unsure = true }
                if (f.icon.isEmpty()) f.icon = icon
            }
            val titles = HashMap<String, Long>()
            // What is already known about titles also counts, because the source that said it may not be read this time.
            sql.rawQuery("SELECT id,name,kind,year,icon FROM title", null).use { c -> while (c.moveToNext()) {
                titles["${c.getInt(2)}:${c.getInt(3)}:${c.getString(1)}"] = c.getLong(0)
                learn(c.getString(1), c.getInt(2), c.getInt(3), c.getString(4))
            } }
            // A matching identifier is more certain than a matching name, so it overwrites it.
            val linked = HashMap<String, String>(); val exact = HashSet<String>()
            val channels = HashMap<String, Channel>()
            var ready = false
            fun prepare() {
                ready = true
                for ((id, keys) in linked.entries.groupBy({ it.value }, { it.key }))
                    channels[id] = Channel(++channelId, keys.minOf { ends[it] ?: 0 }, now + if (keys.any { it in near }) WEEK else DAY_AND_HALF)
            }
            val insTitle = sql.compileStatement("INSERT INTO title VALUES(?,?,?,?,?)")
            val insFts = sql.compileStatement("INSERT INTO fts(docid,norm) VALUES(?,?)")
            val insBody = sql.compileStatement("INSERT OR IGNORE INTO body VALUES(?,?)")
            val ins = sql.compileStatement("INSERT OR IGNORE INTO programme VALUES(?,?,?,?,?)")
            unzipped(file).use { input ->
                Xmltv.read(input, { id, names ->
                    for (name in (names + id).map(Xmltv::match).distinct()) byName[name]?.forEach { if (it.key !in exact && it.key !in linked) linked[it.key] = id }
                    byId[Xmltv.id(id)]?.forEach { linked[it.key] = id; exact += it.key }
                }, { id, start, stop ->
                    if (!ready) prepare()
                    val c = channels[id]
                    c != null && start < c.until && (stop == 0L || stop > from)
                }) { p ->
                    val stop = if (p.stop > p.start) p.stop else p.start + HOUR
                    val kind = Airings.kind(p.categories, p.episode, (stop - p.start) / 60_000)
                    // Only a film is told from another one of the same title by its year.
                    val year = if (kind == Kind.MOVIE || kind == Airings.UNKNOWN) p.year else 0
                    learn(p.title, kind, year, p.icon)
                    val c = channels.getValue(p.channel)
                    if (p.start < c.after) { covered++; return@read }
                    val title = titles.getOrPut("$kind:$year:${p.title}") {
                        insTitle.run { bindLong(1, ++titleId); bindString(2, p.title); bindLong(3, kind.toLong()); bindLong(4, year.toLong()); bindString(5, p.icon); executeInsert() }
                        insFts.run { bindLong(1, titleId); bindString(2, Search.index(Search.titles(p.title).map(Names::norm))); executeInsert() }
                        titleId
                    }
                    val text = p.text.take(600)
                    val body = if (text.isEmpty()) 0 else long(text)
                    if (body != 0L) insBody.run { bindLong(1, body); bindString(2, text); executeInsert() }
                    ins.run { bindLong(1, c.id); bindLong(2, p.start); bindLong(3, stop); bindLong(4, title); bindLong(5, body); executeInsert() }
                    if (stop > c.last) c.last = stop
                    n++
                }
            }
            val insChannel = sql.compileStatement("INSERT INTO channel VALUES(?,$src,?)")
            val insLink = sql.compileStatement("INSERT INTO link VALUES(?,?)")
            // An empty channel should not hide the one from the next source.
            for (c in channels.values) if (c.last > 0) insChannel.run { bindLong(1, c.id); bindLong(2, c.last); executeInsert() }
            for ((key, id) in linked) channels[id]?.takeIf { it.last > 0 }?.let { c -> insLink.run { bindString(1, key); bindLong(2, c.id); executeInsert() } }
            enrich(sql, facts)
            if (n + covered == 0) -1 else n
        }
    }

    /** The server's own guide often has titles alone; the kind, the year and the picture then come from another source or another channel. */
    private fun enrich(sql: SQLiteDatabase, facts: Map<String, Fact>) {
        val poor = sql.rawQuery("SELECT id,name,kind,icon FROM title WHERE kind=0 OR icon=''", null).use { c ->
            ArrayList<Pair<Long, Array<Any>>>().also { while (c.moveToNext()) it += c.getLong(0) to arrayOf(c.getString(1), c.getInt(2), c.getString(3)) }
        }
        sql.compileStatement("UPDATE title SET kind=?,year=CASE WHEN year=0 THEN ? ELSE year END,icon=? WHERE id=?").use { u ->
            for ((id, t) in poor) {
                val f = facts[t[0]] ?: continue
                val kind = t[1] as Int; val icon = t[2] as String
                val new = if (kind == Airings.UNKNOWN && !f.unsure) f.kind else kind
                // A picture of a film must not end up on a series of the same name.
                val picture = icon.ifEmpty { if (f.unsure || f.kind != new) "" else f.icon }
                if (new == kind && picture == icon) continue
                u.bindLong(1, new.toLong()); u.bindLong(2, if (new == Kind.MOVIE) f.year.toLong() else 0); u.bindString(3, picture); u.bindLong(4, id); u.executeUpdateDelete()
            }
        }
    }

    /** A number for a text; never 0. */
    private fun long(s: String): Long {
        var h = -0x340d631b7bdddcdbL
        for (c in s) { h = (h xor c.code.toLong()) * 0x100000001b3L; h = h xor (h ushr 29) }
        return if (h == 0L) 1 else h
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
        val out = HashMap<String, Programme>()
        for (part in keys.chunked(500)) store.readableDatabase.rawQuery(
            "$JOINED WHERE l.key IN (${part.joinToString(",") { "?" }}) AND p.start<=$at AND p.start>${at - 24 * HOUR} AND p.stop>$at ORDER BY s.ord DESC",
            part.toTypedArray()
        ).use { c -> while (c.moveToNext()) out[c.getString(0)] = programme(c) }
        return out
    }

    private fun programme(c: android.database.Cursor) = Programme(c.getString(2), c.getLong(3), c.getLong(4), c.getString(5))

    /** The guide for many channels at once, for the visible rows of the grid. */
    fun range(keys: List<String>, from: Long, to: Long): Map<String, List<Programme>> {
        val out = HashMap<String, ArrayList<Programme>>()
        /** The source being read, and where the more important ones end: two sources never overlap, the next one only continues. */
        class Edge(var ord: Int) { var end = 0L; var before = 0L }
        val edges = HashMap<String, Edge>()
        for (part in keys.chunked(500)) store.readableDatabase.rawQuery(
            "$JOINED WHERE l.key IN (${part.joinToString(",") { "?" }}) AND p.start<$to AND p.start>${from - 24 * HOUR} AND p.stop>$from ORDER BY s.ord,p.start",
            part.toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                val key = c.getString(0)
                val e = edges.getOrPut(key) { Edge(c.getInt(1)) }
                if (e.ord != c.getInt(1)) { e.ord = c.getInt(1); e.before = e.end }
                if (c.getLong(3) < e.before) continue
                e.end = maxOf(e.end, c.getLong(4))
                out.getOrPut(key) { ArrayList() } += programme(c)
            }
        }
        return out
    }

    /** Channels that have a guide. */
    fun have(): Set<Long> = db.channelIds(store.readableDatabase.rawQuery("SELECT DISTINCT key FROM link", null).use { c -> HashSet<String>(c.count * 2).also { while (c.moveToNext()) it += c.getString(0) } })

    /** How far the downloaded guide reaches. */
    fun until(): Long = store.readableDatabase.rawQuery("SELECT MAX(last) FROM channel", null).use { if (it.moveToFirst()) it.getLong(0) else 0 }

    /** From what is on now to the end of the downloaded guide. */
    fun day(key: String, limit: Int = 40): List<Programme> = System.currentTimeMillis().let { range(listOf(key), it, it + WEEK)[key].orEmpty().take(limit) }

    // --- search ---

    private var words: Dictionary? = null
    private var wordsOf = -1

    /** Titles matching [text], from the best one; similar ones with a typo only when nothing else fits. */
    private fun titles(text: Search.Text): List<Pair<Long, Int>> {
        fun match(words: List<Search.Word>) = words.joinToString(" ") { w -> w.forms.joinToString(" OR ") { if (w.prefix) "$it*" else it } }
        val found = LinkedHashMap<Long, Int>()
        fun run(match: String) = store.readableDatabase.rawQuery("SELECT docid,norm FROM fts WHERE norm MATCH ? LIMIT 3000", arrayOf(match))
            .use { c -> while (c.moveToNext()) found.getOrPut(c.getLong(0)) { Search.score(text, c.getString(1)).rank } }
        run(match(text.words))
        for (j in text.joins()) run(match(j))
        val sure = found.filterValues { it <= Search.ANY }
        if (sure.isNotEmpty()) return sure.toList()
        if (words == null || wordsOf != version) {
            wordsOf = version
            words = Dictionary(store.readableDatabase.rawQuery("SELECT term FROM terms WHERE col='*' AND length(term)>2", null).use { c -> List(c.count) { c.moveToNext(); c.getString(0) } })
        }
        val wide = text.words.map { w -> Search.Word((w.forms + w.forms.flatMap { words?.similar(it, w.prefix).orEmpty() }).distinct(), w.prefix) }
        if (wide.zip(text.words).any { (a, b) -> a.forms.size > b.forms.size }) run(match(wide))
        return found.toList()
    }

    /**
     * Broadcasts from now on whose title matches [raw], from the nearest one, only on channels the viewer can see.
     * Under Films and Series also those of an unknown kind come back: the screen shows them once something else tells what they are.
     */
    fun search(raw: String, q: Query, limit: Int = 60, now: Long = System.currentTimeMillis()): List<Airing> {
        val text = Search.Text(raw)
        if (text.folded.length <= 2) return emptyList()
        val rank = titles(text).toMap()
        if (rank.isEmpty()) return emptyList()
        class Row(val title: Long, val channel: Long, val start: Long, val stop: Long, val body: Long)
        class Title(val name: String, val kind: Int, val year: Int, val icon: String)
        val sql = store.readableDatabase
        val titles = HashMap<Long, Title>()
        val rows = ArrayList<Row>()
        for (part in rank.keys.sortedBy { rank[it] }.chunked(500)) {
            val ids = part.joinToString(",")
            sql.rawQuery("SELECT id,name,kind,year,icon FROM title WHERE id IN ($ids)" + if (q.kind == Kind.MOVIE || q.kind == Kind.SERIES) " AND kind IN (0,${q.kind})" else "", null)
                .use { c -> while (c.moveToNext()) titles[c.getLong(0)] = Title(c.getString(1), c.getInt(2), c.getInt(3), c.getString(4)) }
            sql.rawQuery("SELECT title,channel,start,stop,body FROM programme WHERE title IN ($ids) AND stop>$now AND start<${now + WEEK}", null)
                .use { c -> while (c.moveToNext()) if (c.getLong(0) in titles) rows += Row(c.getLong(0), c.getLong(1), c.getLong(2), c.getLong(3), c.getLong(4)) }
        }
        if (rows.isEmpty()) return emptyList()
        val keys = HashMap<Long, ArrayList<String>>()
        sql.rawQuery("SELECT channel,key FROM link WHERE channel IN (${rows.map { it.channel }.distinct().joinToString(",")})", null)
            .use { c -> while (c.moveToNext()) keys.getOrPut(c.getLong(0)) { ArrayList() } += c.getString(1) }
        val seen = db.channels(keys.values.flatten().distinct(), q.with(Kind.LIVE)).toMap()
        val groups = db.groups()
        val shown = HashMap<Long, Pair<Db.Station, String>?>()
        fun station(channel: Long) = shown.getOrPut(channel) {
            val all = keys[channel].orEmpty().mapNotNull { seen[it] }.sortedBy { it.id }
            if (all.isEmpty()) null else groups.merged(all.map { it.id }.toLongArray())[0].let { best -> all.firstOrNull { it.id == best } ?: all[0] }.let { it to "${Xmltv.match(it.name)}:${it.region}" }
        }
        val ranks = HashMap<Showing, Int>()
        val raws = rows.mapNotNull { r ->
            val (s, name) = station(r.channel) ?: return@mapNotNull null
            val t = titles.getValue(r.title)
            Airings.Raw(t.name, t.kind, t.year, t.icon, Showing(r.start, r.stop, s.id, s.name, name, s.logo, r.body).also { ranks[it] = rank.getValue(r.title) })
        }
        // With very many of them the best matching ones stay, and those still go from the nearest.
        return Airings.group(raws).let { all -> if (all.size <= limit) all else all.sortedBy { a -> a.showings.minOf { ranks[it] ?: Search.FUZZY } }.take(limit).sortedBy { it.showings[0].start } }
    }

    fun text(s: Showing): String = if (s.body == 0L) "" else store.readableDatabase.rawQuery("SELECT text FROM body WHERE id=${s.body}", null).use { if (it.moveToFirst()) it.getString(0) else "" }

    private companion object {
        const val HOUR = 3600_000L
        const val FRESH = 12 * HOUR
        const val DAY_AND_HALF = 36 * HOUR
        const val WEEK = 7 * 24 * HOUR
        const val JOINED = "SELECT l.key,s.ord,t.name,p.start,p.stop,IFNULL(b.text,'') FROM link l CROSS JOIN channel c ON c.id=l.channel CROSS JOIN source s ON s.id=c.src " +
            "CROSS JOIN programme p ON p.channel=c.id CROSS JOIN title t ON t.id=p.title LEFT JOIN body b ON b.id=p.body"
    }
}
