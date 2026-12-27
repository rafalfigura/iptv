package pl.szybkatv.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONObject
import pl.szybkatv.R
import pl.szybkatv.core.CategoryInfo
import pl.szybkatv.core.Hash
import pl.szybkatv.core.Kind
import pl.szybkatv.core.LongIndex
import pl.szybkatv.core.M3u
import pl.szybkatv.core.Names
import pl.szybkatv.core.Place
import pl.szybkatv.core.Search
import pl.szybkatv.core.XtreamLogin
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream
import pl.szybkatv.tr

/** Downloads the playlist to a file and then brings the database up to date in one go. */
class Importer(
    private val context: Context, private val db: Db,
    /** Receives the previous and the new number of items; false keeps the previous playlist. */
    private val accept: (old: Int, new: Int) -> Boolean = { _, _ -> true },
    private val status: (String) -> Unit,
) {
    class Suspicious(old: Int, val count: Int) : IOException(tr(R.string.list_too_short, count, old))


    /**
     * Files already downloaded survive an interruption, so that a film started in the middle does not mean downloading everything again.
     * They are used only for the same account data and for a few hours. Says whether anything on the playlist has changed.
     */
    fun run(source: Source): Boolean {
        val all = File(context.cacheDir, "import")
        val sign = java.security.MessageDigest.getInstance("SHA-256").digest("${source.id} ${source.url} ${source.user} ${source.pass}".toByteArray()).take(12).joinToString("") { "%02x".format(it) }
        val now = System.currentTimeMillis()
        // Parts of other accounts wait for their turn, unless they are old.
        all.listFiles().orEmpty().filter { it.isFile || it.name.startsWith("${source.id}-") && it.name != "${source.id}-$sign" || now - it.lastModified() !in 0..KEEP }.forEach { it.deleteRecursively() }
        val dir = File(all, "${source.id}-$sign").apply { mkdirs() }
        var keep = false
        try {
            return if (source.xtream) xtream(source, dir) else m3u(source, dir)
        } catch (e: Halted) { keep = true; throw e } catch (e: Vpn.Blocked) { keep = true; throw e }
        finally { if (!keep) dir.deleteRecursively() }
    }

    /** Downloads [url] to [to], unless it is already there whole. */
    private fun part(url: String, ua: String, to: File, progress: (Long) -> Unit) {
        if (to.exists()) return
        val some = File(to.path + ".part")
        Net.turn(url, 60_000) { Net.download(url, ua, some, progress) }
        if (!some.renameTo(to)) throw IOException(tr(R.string.list_save_failed))
    }

    // --- account ---

    private class Part(val kind: Int, val label: String, val categories: String, val streams: String)

    private fun xtream(source: Source, dir: File): Boolean {
        val login = source.login
        checkLogin(login, source.userAgent)
        val parts = listOf(
            Part(Kind.LIVE, tr(R.string.imp_channels), "get_live_categories", "get_live_streams"),
            Part(Kind.MOVIE, tr(R.string.movies_low), "get_vod_categories", "get_vod_streams"),
            Part(Kind.SERIES, tr(R.string.series_low), "get_series_categories", "get_series"),
        )
        for (p in parts) {
            status(tr(R.string.imp_downloading, p.label))
            part(login.api(p.categories), source.userAgent, File(dir, p.categories)) {}
            part(login.api(p.streams), source.userAgent, File(dir, p.streams)) {
                status(tr(R.string.imp_downloading_mb, p.label, it shr 20))
            }
        }
        return replace(source, dir) { w ->
            for (p in parts) {
                val names = HashMap<String, String>()
                var all = 0; var bad = 0; val before = w.total
                objects(File(dir, p.categories)) { o ->
                    val name = o["category_name"].orEmpty()
                    names[o["category_id"].orEmpty()] = name
                    w.category(p.kind, name)
                }
                objects(File(dir, p.streams)) { o ->
                    all++
                    val id = o[if (p.kind == Kind.SERIES) "series_id" else "stream_id"].orEmpty()
                    val name = o["name"].orEmpty()
                    // Number 0 belongs to provider notices pretending to be a channel, e.g. "Zaraz koniec abonamentu!".
                    if (id.isEmpty() || id == "0" || name.isBlank()) { bad++; return@objects }
                    w.item(
                        kind = p.kind, raw = name, group = names[o["category_id"].orEmpty()].orEmpty(),
                        logo = o["stream_icon"] ?: o["cover"].orEmpty(), url = id,
                        ext = o["container_extension"].orEmpty(), key = "${source.id}:${p.kind}:$id",
                        rating = o["rating"]?.toFloatOrNull() ?: 0f,
                        added = (o["added"] ?: o["last_modified"])?.toLongOrNull() ?: 0L,
                        others = listOfNotNull(o["title"], o["original_name"], o["o_name"], o["original_title"]),
                        epg = o["epg_channel_id"].orEmpty(),
                        newEpisodes = p.kind == Kind.SERIES, tmdb = (o["tmdb"] ?: o["tmdb_id"])?.toIntOrNull()?.coerceAtLeast(0) ?: 0,
                        year = (o["year"] ?: o["releaseDate"] ?: o["release_date"])?.take(4)?.toIntOrNull() ?: 0,
                    )
                }
                android.util.Log.i("SzybkaTV", "Import, ${p.label}: serwer $all, zapisane ${w.total - before}, bez nazwy lub numeru $bad, nagłówki ${all - bad - w.total + before}")
            }
        }
    }

    /** Reads an array of objects as a stream; skips nested fields. */
    private fun objects(file: File, onObject: (Map<String, String>) -> Unit) {
        JsonReader(file.bufferedReader()).use { r ->
            r.isLenient = true
            val top = r.peek()
            if (top == JsonToken.BEGIN_OBJECT) r.beginObject()
            else if (top == JsonToken.BEGIN_ARRAY) r.beginArray()
            else return
            val row = HashMap<String, String>()
            while (r.hasNext()) {
                if (top == JsonToken.BEGIN_OBJECT) r.nextName()
                if (r.peek() != JsonToken.BEGIN_OBJECT) { r.skipValue(); continue }
                row.clear()
                r.beginObject()
                while (r.hasNext()) {
                    val name = r.nextName()
                    if (r.peek() == JsonToken.STRING || r.peek() == JsonToken.NUMBER) {
                        val v = r.nextString()
                        if (v.isNotEmpty()) row[name] = v
                    } else r.skipValue()
                }
                r.endObject()
                onObject(row)
            }
        }
    }

    // --- playlist file ---

    private fun m3u(source: Source, dir: File): Boolean {
        val local = source.localFile(context)
        val file = local ?: File(dir, "list.m3u")
        if (local != null) {
            if (!local.exists()) throw IOException(tr(R.string.no_list_file))
        } else {
            status(tr(R.string.imp_list))
            part(source.url, source.userAgent, file) { status(tr(R.string.imp_list_mb, it shr 20)) }
        }
        return replace(source, dir) { w ->
            val ok = M3u.read(unzipped(file).bufferedReader(), w::guide) { e ->
                val kind = M3u.kindOf(e)
                val ep = if (kind == Kind.SERIES) Names.episode(e.name) else null
                if (ep != null) w.episode(ep.show, e.group, e.logo, ep.season, ep.episode, ep.title, e.url, e.userAgent, e.referer)
                else {
                    val k = if (kind == Kind.SERIES) Kind.MOVIE else kind
                    w.item(k, e.name, e.group, e.logo, e.url, "", "${source.id}:${e.url}", ua = e.userAgent, ref = e.referer, region = e.region,
                        epg = e.epg, others = listOf(e.other), added = w.firstSeen(e.url))
                }
            }
            if (!ok) throw IOException(tr(R.string.imp_not_list))
        }
    }

    private fun unzipped(file: File): InputStream {
        val s = BufferedInputStream(file.inputStream(), 1 shl 16)
        s.mark(2)
        val gz = s.read() == 0x1F && s.read() == 0x8B
        s.reset()
        return if (gz) GZIPInputStream(s) else s
    }

    // --- writing ---

    /**
     * Compares the downloaded playlist with the stored one and writes only the differences. Everything slow happens before
     * the transaction, because as long as it lasts nothing else can be stored, for example what the viewer adds to "To watch".
     */
    private fun replace(source: Source, dir: File, fill: (Writer) -> Unit): Boolean {
        val read = db.readableDatabase
        val notes = notes(context, source.id)
        val rules = rules()
        val before = db.source(source.id) ?: return false
        val known = Known.load(notes, before.updated, rules)
        val (items, episodes) = known ?: (Known.items(read, source.id) to Known.episodes(read, source.id))
        var w = Writer(read, source.id, items, episodes, File(dir, "changes"))
        try {
            w.use(fill)
            if (w.total == 0) throw IOException(tr(R.string.list_empty_low))
            if (!accept(items.size + episodes.size, w.total)) throw Suspicious(items.size + episodes.size, w.total)
            var ids = w.numbers()
            val whole = ids == null
            if (ids == null) {
                // Too much has changed or there is no room between the numbers: everything goes in anew, with room for later.
                w = Writer(read, source.id, Known(), Known(), File(dir, "changes"))
                w.use(fill)
                ids = w.numbers() ?: throw IOException(tr(R.string.list_save_failed))
            }
            // Never the same twice, because the notes are recognized by it.
            val at = System.currentTimeMillis().let { if (it == before.updated) it + 1 else it }
            val fresh = File(notes.path + ".new")
            w.keep(fresh, at, rules, ids)
            val changed = store(source, w, ids, whole, at) ?: return false
            // Without good notes it is not known whether the groups were finished last time.
            if (!whole && (changed || known == null)) { status(tr(R.string.imp_joining)); db.regroup() }
            if (!fresh.renameTo(notes)) notes.delete()
            return changed
        } finally { File(dir, "changes").delete() }
    }

    /** Names may be read differently by a new version of the app, so then every item is read again. */
    private fun rules(): Long = try { @Suppress("DEPRECATION") context.packageManager.getPackageInfo(context.packageName, 0).versionCode.toLong() } catch (e: android.content.pm.PackageManager.NameNotFoundException) { 0 }

    /** Whether anything on the playlist has changed; null when the account was deleted in the meantime. */
    private fun store(source: Source, w: Writer, ids: LongArray, whole: Boolean, at: Long): Boolean? {
        val sql = db.writableDatabase
        sql.beginTransactionNonExclusive()
        try {
            if (sql.rawQuery("SELECT 1 FROM source WHERE id=${source.id}", null).use { !it.moveToFirst() }) return null
            if (whole) {
                sql.execSQL("DELETE FROM version WHERE item IN (SELECT id FROM item WHERE source=${source.id})")
                db.clearSource(sql, source.id)
            }
            val changed = w.store(sql, ids) || whole
            if (whole) { status(tr(R.string.imp_joining)); db.regroup(sql) }
            sql.execSQL("UPDATE source SET updated=$at WHERE id=${source.id}")
            sql.setTransactionSuccessful()
            return changed
        } finally {
            sql.endTransaction()
            db.regrouped()
        }
    }

    /** A series from a playlist file; its row is finished only after all episodes, because a new one changes it. */
    private class Show(val place: Int, val row: StoredItem, var since: Long)

    /** An item whose name has not been read yet, at its place on the playlist. */
    private class Unread(val place: Int, val item: () -> StoredItem)

    /** Reads the new playlist: what is the same as before is only counted, and the rest waits in [file] for [store]. */
    private inner class Writer(private val reader: SQLiteDatabase, private val source: Long, private val old: Known, private val oldParts: Known, private val file: File) {
        private val items = Known(old.size + 64)
        private val parts = Known(oldParts.size + 16)
        val total get() = items.size + parts.size
        private val h = Hash()
        private lateinit var out: java.io.DataOutputStream
        private var changes = 0
        private val waiting = ArrayList<Unread>()
        private val helpers = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, 3)
        private val pool = java.util.concurrent.Executors.newFixedThreadPool(helpers)

        private val cats = LinkedHashMap<String, Pair<Int, CategoryInfo>>()
        private val urls = LinkedHashSet<String>()

        private val shows = HashMap<String, Show>()

        private val now = System.currentTimeMillis() / 1000
        private val seenAt = ArrayList<Long>()
        private val seen = LongIndex()
        private var seenBefore = 0
        private val seenNew = ArrayList<Long>()

        /** Runs [fill] and then finishes what could be known only at the end. */
        fun use(fill: (Writer) -> Unit) {
            reader.rawQuery("SELECT hash,at FROM firstseen WHERE source=$source", null).use { c -> while (c.moveToNext()) { seen[c.getLong(0)] = seenAt.size; seenAt += c.getLong(1) } }
            seenBefore = seenAt.size
            java.io.DataOutputStream(file.outputStream().buffered(1 shl 16)).use {
                out = it
                try { fill(this); read() } finally { pool.shutdown() }
                // A series that was already on the playlist and got a new episode.
                for (s in shows.values) s.row.run { note(s.place, if (s.since == 0L) this else StoredItem(kind, cat, name, norm, region, quality, year, rating, s.since, true, logo, url, ext, key, ua, ref, alt, epg, raw, tmdb, index)) }
                out.writeByte(END)
            }
        }

        fun guide(url: String) { urls += url }

        /** When this item appeared on the playlist for the first time, in seconds. Nothing is new when the playlist is loaded for the first time. */
        fun firstSeen(id: String): Long {
            val d = java.security.MessageDigest.getInstance("MD5").digest("$source:$id".toByteArray())
            val hash = java.nio.ByteBuffer.wrap(d).long
            val n = seen[hash]
            if (n >= 0) return seenAt[n]
            val at = if (seenBefore == 0) 0 else now
            seen[hash] = seenAt.size; seenAt += at; seenNew += hash
            return at
        }

        fun category(kind: Int, raw: String): CategoryInfo = cats.getOrPut("$kind:$raw") { kind to Names.category(raw) }.second

        private fun counted() { if (total % 5_000 == 0) status(tr(R.string.imp_checking, total / 1000)) }

        fun item(
            kind: Int, raw: String, group: String, logo: String, url: String, ext: String, key: String,
            rating: Float = 0f, added: Long = 0, year: Int = 0, ua: String = "", ref: String = "", region: String = "",
            others: List<String> = emptyList(), epg: String = "", newEpisodes: Boolean = false, tmdb: Int = 0,
        ) {
            if (kind == Kind.LIVE && Names.isHeader(raw)) return
            val info = category(kind, group)
            h.add(kind).add(raw).add(group).add(logo).add(url).add(ext).add(rating.toRawBits()).add(added).add(year).add(ua).add(ref).add(region).add(epg).add(if (newEpisodes) 1 else 0).add(tmdb)
            for (o in others) h.add(o)
            val sent = h.take()
            val k = items.free(h.add(key).take())
            val was = old.find(k)
            if (was >= 0 && old.raw[was] == sent) items.add(k, sent, old.row[was], old.text[was], old.id[was])
            else {
                val n = items.add(k, sent)
                waiting += Unread(n) { row(kind, raw, group, info, logo, url, ext, key, rating, added, year, ua, ref, region, others, epg, newEpisodes, tmdb) }
                if (waiting.size == BATCH) read()
            }
            counted()
        }

        /** Reading names is the slowest part, so several cores share it; the results go to the file in order. */
        private fun read() {
            val next = java.util.concurrent.atomic.AtomicInteger()
            val all = arrayOfNulls<StoredItem>(waiting.size)
            val work = { while (true) { val from = next.getAndAdd(64); if (from >= all.size) break; for (i in from until minOf(from + 64, all.size)) all[i] = waiting[i].item() } }
            val others = if (all.size <= 64) emptyList() else List(helpers) { java.util.concurrent.FutureTask(work, Unit).also { pool.execute(it) } }
            work()
            for (o in others) o.get()
            for ((i, u) in waiting.withIndex()) note(u.place, all[i]!!)
            waiting.clear()
        }

        private fun row(
            kind: Int, raw: String, group: String, info: CategoryInfo, logo: String, url: String, ext: String, key: String, rating: Float, added: Long, year: Int,
            ua: String, ref: String, region: String, others: List<String>, epg: String, newEpisodes: Boolean, tmdb: Int,
        ): StoredItem {
            val n = Names.parse(raw, kind, info, region)
            // The other titles have prefixes and a year too, so they go through the same cleaning.
            val titles = Search.titles(n.name, others.filter { it.isNotEmpty() && it != raw }.map { Names.parse(it, kind).name })
            return StoredItem(kind, "$kind:$group", n.name, n.norm, n.region, n.quality, if (n.year > 0) n.year else year, rating, added, newEpisodes, logo, url, ext, key, ua, ref,
                titles.drop(1).joinToString("\n") { it.replace('\n', ' ') }, epg, raw, tmdb, Search.index(titles.map(Names::norm)))
        }

        /** The item at place [n] turned out to be [r]; it goes to the file when it is new or different. */
        private fun note(n: Int, r: StoredItem) {
            val row = r.hash(h); val text = h.add(r.index).take()
            val was = old.find(items.key[n])
            items.row[n] = row; items.text[n] = text
            if (was >= 0) items.id[n] = old.id[was]
            if (was >= 0 && old.row[was] == row && old.text[was] == text) return
            out.writeByte(if (was < 0) NEW else if (old.text[was] == text) ROW else TEXT); out.writeInt(n); r.write(out)
            changes++
        }

        fun episode(
            show: String, group: String, logo: String, season: Int, number: Int, title: String,
            url: String, ua: String, ref: String,
        ) {
            val showKey = "$source:show:$group:${Names.norm(show)}"
            val since = firstSeen(url)
            val s = shows.getOrPut(showKey) {
                val r = row(Kind.SERIES, show, group, category(Kind.SERIES, group), logo, "", "", showKey, 0f, firstSeen(showKey), 0, "", "", "", emptyList(), "", false, 0)
                Show(items.add(items.free(h.add(showKey).take())), r, 0).also { counted() }
            }
            if (since > 0 && since > s.row.added && since > s.since) s.since = since
            val p = StoredEpisode(s.place, showKey, season, number, title, url, "$source:$url", ua, ref)
            val row = p.hash(h)
            val k = parts.free(h.add(p.key).take())
            val was = oldParts.find(k)
            val n = parts.add(k, 0, row, 0, if (was >= 0) oldParts.id[was] else 0)
            if (was < 0 || oldParts.row[was] != row) { out.writeByte(if (was < 0) NEW_PART else PART); out.writeInt(n); p.write(out); changes++ }
            counted()
        }

        /** The numbers of all items; null when it is better to write everything anew. */
        fun numbers(): LongArray? {
            val now = items.id.copyOf(items.size)
            val stay = Place.kept(now)
            val first = stay.firstOrNull { it != 0L }
            // The first loading, or nothing left of the old playlist.
            if (first == null) return if (old.size > 0) null else LongArray(items.size).let { Place.ids(it, one("SELECT IFNULL(MAX(id),0) FROM item") + ROOM, TOP) }
            val last = stay.last { it != 0L }
            // Numbers of other playlists stand before and after the numbers of this one, never among them.
            if (one("SELECT COUNT(*) FROM (SELECT 1 FROM item WHERE id>$first AND id<$last AND source<>$source LIMIT 1)") > 0) return null
            val out = Place.ids(now, one("SELECT IFNULL(MAX(id),0) FROM item WHERE id<$first AND source<>$source"), one("SELECT IFNULL(MIN(id),$TOP) FROM item WHERE id>$last AND source<>$source")) ?: return null
            val moved = now.indices.count { now[it] != 0L && now[it] != out[it] }
            val gone = old.size - now.count { it != 0L }
            return out.takeIf { (changes + moved + gone) * 2L <= total }
        }

        private fun one(q: String) = reader.rawQuery(q, null).use { it.moveToFirst(); it.getLong(0) }

        /** Notes for the next refresh. */
        fun keep(to: File, at: Long, rules: Long, ids: LongArray) {
            val was = items.id.copyOf(items.size)
            ids.copyInto(items.id)
            // Episodes get their numbers here, because their order does not depend on them.
            var next = one("SELECT IFNULL(MAX(id),0) FROM episode")
            for (n in 0 until parts.size) if (parts.id[n] == 0L) parts.id[n] = ++next
            Known.save(to, at, rules, items, parts)
            was.copyInto(items.id)
        }

        /** Writes the differences; says whether there were any that could be seen. */
        fun store(sql: SQLiteDatabase, ids: LongArray): Boolean {
            status(tr(R.string.imp_saving))
            var any = categories(sql)
            for (n in 0 until old.size) if (items.find(old.key[n]) < 0) { val id = old.id[n]; for (q in listOf("item WHERE id=", "fts WHERE docid=", "version WHERE item=")) sql.execSQL("DELETE FROM $q$id"); any = true }
            for (n in 0 until oldParts.size) if (parts.find(oldParts.key[n]) < 0) { sql.execSQL("DELETE FROM episode WHERE id=${oldParts.id[n]}"); any = true }
            if (move(sql, ids)) any = true
            val cat = HashMap<String, Long>()
            sql.rawQuery("SELECT id,kind,raw FROM category WHERE source=$source", null).use { c -> while (c.moveToNext()) cat["${c.getInt(1)}:${c.getString(2)}"] = c.getLong(0) }
            var done = 0
            sql.compileStatement("INSERT OR REPLACE INTO item VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)").use { insItem ->
            sql.compileStatement("INSERT INTO fts(docid,norm) VALUES(?,?)").use { insFts ->
            sql.compileStatement("INSERT OR REPLACE INTO episode VALUES(?,?,?,?,?,?,?,?,?,?)").use { insEp ->
            java.io.DataInputStream(file.inputStream().buffered(1 shl 16)).use { i ->
                while (true) {
                    val what = i.readByte().toInt()
                    if (what == END) break
                    val n = i.readInt()
                    if (++done % 5_000 == 0) status(tr(R.string.imp_saving_n, done / 1000))
                    if (what == NEW_PART || what == PART) StoredEpisode.read(i).run {
                        insEp.bindLong(1, parts.id[n]); insEp.bindLong(2, source); insEp.bindLong(3, ids[this.show]); insEp.bindLong(4, season.toLong())
                        insEp.bindLong(5, number.toLong()); insEp.bindString(6, title); insEp.bindString(7, url); insEp.bindString(8, key)
                        insEp.bindString(9, ua); insEp.bindString(10, ref); insEp.executeInsert()
                    } else StoredItem.read(i).run {
                        val id = ids[n]
                        insItem.bindLong(1, id); insItem.bindLong(2, source); insItem.bindLong(3, kind.toLong()); insItem.bindLong(4, cat.getValue(this.cat))
                        insItem.bindString(5, name); insItem.bindString(6, norm); insItem.bindString(7, region); insItem.bindLong(8, quality.toLong())
                        insItem.bindLong(9, year.toLong()); insItem.bindDouble(10, rating.toDouble()); insItem.bindLong(11, added); insItem.bindLong(12, if (newEpisodes) 1 else 0)
                        insItem.bindString(13, logo); insItem.bindString(14, url); insItem.bindString(15, ext); insItem.bindString(16, key)
                        insItem.bindString(17, ua); insItem.bindString(18, ref); insItem.bindString(19, alt); insItem.bindString(20, epg); insItem.bindString(21, raw); insItem.bindLong(22, tmdb.toLong())
                        insItem.executeInsert()
                        if (what == TEXT) sql.execSQL("DELETE FROM fts WHERE docid=$id")
                        if (what != ROW) { insFts.bindLong(1, id); insFts.bindString(2, index); insFts.executeInsert() }
                    }
                }
            } } } }
            sql.compileStatement("INSERT OR IGNORE INTO firstseen VALUES(?,?,?)").use { s -> for (hash in seenNew) { s.bindLong(1, hash); s.bindLong(2, source); s.bindLong(3, seenAt[seen[hash]]); s.executeInsert() } }
            sql.execSQL("DELETE FROM guideurl WHERE source=$source")
            for (u in urls) sql.execSQL("INSERT OR IGNORE INTO guideurl VALUES($source,?)", arrayOf(u))
            return any || changes > 0
        }

        /** Gives moved items their new numbers. Through negative ones, because a new number may still belong to another moved item. */
        private fun move(sql: SQLiteDatabase, ids: LongArray): Boolean {
            val moved = ids.indices.filter { items.id[it] != 0L && items.id[it] != ids[it] }
            if (moved.isEmpty()) return false
            val texts = moved.map { n ->
                val was = items.id[n]
                val text = sql.rawQuery("SELECT norm FROM fts WHERE docid=$was", null).use { if (it.moveToFirst()) it.getString(0) else "" }
                sql.execSQL("DELETE FROM fts WHERE docid=$was"); sql.execSQL("DELETE FROM version WHERE item=$was")
                sql.execSQL("UPDATE item SET id=${-ids[n]} WHERE id=$was"); sql.execSQL("UPDATE episode SET show=${-ids[n]} WHERE show=$was")
                text
            }
            sql.execSQL("UPDATE item SET id=-id WHERE id<0"); sql.execSQL("UPDATE episode SET show=-show WHERE show<0")
            for ((n, t) in moved.zip(texts)) sql.execSQL("INSERT INTO fts(docid,norm) VALUES(${ids[n]},?)", arrayOf(t))
            return true
        }

        /** Categories in the provider's order; says whether anything changed. */
        private fun categories(sql: SQLiteDatabase): Boolean {
            class Cat(val id: Long, val name: String, val adult: Boolean)
            val was = LinkedHashMap<String, Cat>()
            sql.rawQuery("SELECT id,kind,raw,name,adult FROM category WHERE source=$source ORDER BY id", null).use { c -> while (c.moveToNext()) was["${c.getInt(1)}:${c.getString(2)}"] = Cat(c.getLong(0), c.getString(3), c.getInt(4) == 1) }
            if (was.size == cats.size && was.entries.zip(cats.entries).all { (a, b) -> a.key == b.key && a.value.name == b.value.second.name && a.value.adult == b.value.second.adult }) return false
            fun one(q: String) = sql.compileStatement(q).use { it.simpleQueryForLong() }
            val now = LongArray(cats.size).also { var n = 0; for (key in cats.keys) it[n++] = was[key]?.id ?: 0 }
            val some = now.filter { it != 0L }
            val near = if (some.isEmpty() || some != some.sorted() || one("SELECT COUNT(*) FROM category WHERE id>${some.first()} AND id<${some.last()} AND source<>$source") > 0) null
                else Place.ids(now, one("SELECT IFNULL(MAX(id),0) FROM category WHERE id<${some.first()} AND source<>$source"), one("SELECT IFNULL(MIN(id),$TOP) FROM category WHERE id>${some.last()} AND source<>$source"))
            // Without room between the numbers all go to the end, and the items follow their categories.
            val ids = near ?: one("SELECT IFNULL(MAX(id),0) FROM category").let { max -> LongArray(cats.size) { max + (it + 1) * Place.STEP } }
            sql.execSQL("DELETE FROM category WHERE source=$source")
            var n = 0
            for ((key, c) in cats) {
                val (kind, info) = c; val raw = key.substringAfter(':'); val id = ids[n]
                sql.execSQL("INSERT INTO category SELECT $id,$source,$kind,?,?,${if (info.adult) 1 else 0},EXISTS(SELECT 1 FROM hidden WHERE source=$source AND kind=$kind AND raw=?)", arrayOf(raw, info.name, raw))
                if (now[n] != 0L && now[n] != id) sql.execSQL("UPDATE item SET cat=$id WHERE kind=$kind AND cat=${now[n]}")
                n++
            }
            return true
        }
    }

    companion object {
        /** How long downloaded parts are good for continuing. */
        private const val KEEP = 6 * 3600_000L

        /** The highest number of an item; [pl.szybkatv.core.Groups] has room for a little more. */
        private const val TOP = 1L shl 38
        /** Free numbers before the first item of a playlist, for those that will come to its beginning. */
        private const val ROOM = 1L shl 20

        /** How many names are read together. */
        private const val BATCH = 2048
        private const val END = 0; private const val NEW = 1; private const val ROW = 2; private const val TEXT = 3; private const val NEW_PART = 4; private const val PART = 5

        /** What the last refresh of account [source] left for the next one. */
        fun notes(context: Context, source: Long) = File(context.filesDir, "notes/$source")

        /** Throws an exception with a readable description when the account does not work. */
        fun checkLogin(login: XtreamLogin, ua: String) {
            val info = try {
                JSONObject(Net.text(login.api(), ua)).optJSONObject("user_info")
            } catch (e: org.json.JSONException) {
                null
            } ?: throw IOException(tr(R.string.account_unknown))
            if (info.optString("auth") != "1") throw IOException(tr(R.string.wrong_login))
            val status = info.optString("status")
            if (status.isNotEmpty() && status != "null" && !status.equals("Active", true) && !status.equals("Trial", true))
                throw IOException(Health.blockedAccount(status) ?: tr(R.string.account_inactive, status))
        }
    }

}
