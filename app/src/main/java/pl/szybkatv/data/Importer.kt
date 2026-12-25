package pl.szybkatv.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.util.JsonReader
import android.util.JsonToken
import org.json.JSONObject
import pl.szybkatv.core.CategoryInfo
import pl.szybkatv.core.Kind
import pl.szybkatv.core.M3u
import pl.szybkatv.core.Names
import pl.szybkatv.core.Search
import pl.szybkatv.core.XtreamLogin
import java.io.BufferedInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.zip.GZIPInputStream

/** Downloads the playlist to a file and then swaps it in the database in one go. */
class Importer(
    private val context: Context, private val db: Db,
    /** Receives the previous and the new number of items; false keeps the previous playlist. */
    private val accept: (old: Int, new: Int) -> Boolean = { _, _ -> true },
    private val status: (String) -> Unit,
) {
    class Suspicious(old: Int, val count: Int) : IOException("nowa lista jest podejrzanie krótka ($count zamiast $old), zostaje poprzednia")


    /**
     * Files already downloaded survive an interruption, so that a film started in the middle does not mean downloading everything again.
     * They are used only for the same account data and for a few hours.
     */
    fun run(source: Source) {
        val all = File(context.cacheDir, "import")
        val sign = java.security.MessageDigest.getInstance("SHA-256").digest("${source.id} ${source.url} ${source.user} ${source.pass}".toByteArray()).take(12).joinToString("") { "%02x".format(it) }
        val now = System.currentTimeMillis()
        // Parts of other accounts wait for their turn, unless they are old.
        all.listFiles().orEmpty().filter { it.isFile || it.name.startsWith("${source.id}-") && it.name != "${source.id}-$sign" || now - it.lastModified() !in 0..KEEP }.forEach { it.deleteRecursively() }
        val dir = File(all, "${source.id}-$sign").apply { mkdirs() }
        var keep = false
        try {
            if (source.xtream) xtream(source, dir) else m3u(source, dir)
        } catch (e: Halted) { keep = true; throw e } catch (e: Vpn.Blocked) { keep = true; throw e }
        finally { if (!keep) dir.deleteRecursively() }
    }

    /** Downloads [url] to [to], unless it is already there whole. */
    private fun part(url: String, ua: String, to: File, progress: (Long) -> Unit) {
        if (to.exists()) return
        val some = File(to.path + ".part")
        Net.turn(url, 60_000) { Net.download(url, ua, some, progress) }
        if (!some.renameTo(to)) throw IOException("Nie udało się zapisać listy")
    }

    // --- account ---

    private class Part(val kind: Int, val label: String, val categories: String, val streams: String)

    private fun xtream(source: Source, dir: File) {
        val login = source.login
        checkLogin(login, source.userAgent)
        val parts = listOf(
            Part(Kind.LIVE, "kanały", "get_live_categories", "get_live_streams"),
            Part(Kind.MOVIE, "filmy", "get_vod_categories", "get_vod_streams"),
            Part(Kind.SERIES, "seriale", "get_series_categories", "get_series"),
        )
        for (p in parts) {
            status("Pobieram ${p.label}…")
            part(login.api(p.categories), source.userAgent, File(dir, p.categories)) {}
            part(login.api(p.streams), source.userAgent, File(dir, p.streams)) {
                status("Pobieram ${p.label}… ${it shr 20} MB")
            }
        }
        replace(source) { w ->
            for (p in parts) {
                val names = HashMap<String, String>()
                var all = 0; var bad = 0; val before = w.total
                objects(File(dir, p.categories)) { o ->
                    val name = o["category_name"].orEmpty()
                    names[o["category_id"].orEmpty()] = name
                    w.category(p.kind, name)
                }
                objects(File(dir, p.streams)) { o ->
                    if (++all % 5_000 == 0) status("Zapisuję ${p.label}… ${all / 1000} tys.")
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

    private fun m3u(source: Source, dir: File) {
        val local = source.localFile(context)
        val file = local ?: File(dir, "list.m3u")
        if (local != null) {
            if (!local.exists()) throw IOException("Brak pliku listy")
        } else {
            status("Pobieram listę…")
            part(source.url, source.userAgent, file) { status("Pobieram listę… ${it shr 20} MB") }
        }
        replace(source) { w ->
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
            if (!ok) throw IOException("Pod tym adresem nie ma listy kanałów")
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

    private fun replace(source: Source, fill: (Writer) -> Unit) {
        status("Zapisuję…")
        val sql = db.writableDatabase
        sql.beginTransactionNonExclusive()
        try {
            val old = sql.rawQuery("SELECT (SELECT COUNT(*) FROM item WHERE source=${source.id})+(SELECT COUNT(*) FROM episode WHERE source=${source.id})", null)
                .use { it.moveToFirst(); it.getInt(0) }
            db.clearSource(sql, source.id)
            val w = Writer(sql, source.id)
            fill(w)
            if (w.total == 0) throw IOException("Lista jest pusta")
            if (!accept(old, w.total)) throw Suspicious(old, w.total)
            w.finish()
            status("Łączę wersje…")
            db.regroup(sql)
            sql.execSQL("UPDATE source SET updated=${System.currentTimeMillis()} WHERE id=${source.id}")
            sql.setTransactionSuccessful()
        } finally {
            sql.endTransaction()
            db.regrouped()
        }
    }

    private inner class Writer(private val sql: SQLiteDatabase, private val source: Long) {
        var total = 0
        private var itemId = max("item")
        private var catId = max("category")
        private var epId = max("episode")
        private val cats = HashMap<String, Pair<Long, CategoryInfo>>()
        private val shows = HashMap<String, Long>()
        private val hidden = HashSet<String>().also { set ->
            sql.rawQuery("SELECT kind,raw FROM hidden WHERE source=$source", null).use { c ->
                while (c.moveToNext()) set += "${c.getInt(0)}:${c.getString(1)}"
            }
        }
        private val insItem = sql.compileStatement("INSERT INTO item VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)")
        private val insFts = sql.compileStatement("INSERT INTO fts(docid,norm) VALUES(?,?)")
        private val insCat = sql.compileStatement("INSERT INTO category VALUES(?,?,?,?,?,?,?)")
        private val insEp = sql.compileStatement("INSERT INTO episode VALUES(?,?,?,?,?,?,?,?,?,?)")

        private val now = System.currentTimeMillis() / 1000
        private val fresh = HashMap<Long, Long>()
        private val insSeen = sql.compileStatement("INSERT OR IGNORE INTO firstseen VALUES(?,?,?)")
        private val getSeen = sql.compileStatement("SELECT at FROM firstseen WHERE hash=?")
        /** Nothing is new when the playlist is loaded for the first time. */
        private val initial = sql.rawQuery("SELECT 1 FROM firstseen WHERE source=$source LIMIT 1", null).use { !it.moveToFirst() }

        init { sql.execSQL("DELETE FROM guideurl WHERE source=$source") }

        fun guide(url: String) = sql.execSQL("INSERT OR IGNORE INTO guideurl VALUES($source,?)", arrayOf(url))

        /** When this item appeared on the playlist for the first time, in seconds. */
        fun firstSeen(id: String): Long {
            val d = java.security.MessageDigest.getInstance("MD5").digest("$source:$id".toByteArray())
            val hash = java.nio.ByteBuffer.wrap(d).long
            insSeen.run { bindLong(1, hash); bindLong(2, source); bindLong(3, if (initial) 0 else now); executeInsert() }
            return getSeen.run { bindLong(1, hash); simpleQueryForLong() }
        }

        fun finish() { for ((id, at) in fresh) sql.execSQL("UPDATE item SET added=$at,neweps=1 WHERE id=$id") }

        private fun max(table: String) = sql.compileStatement("SELECT IFNULL(MAX(id),0) FROM $table").use { it.simpleQueryForLong() }

        fun category(kind: Int, raw: String): Pair<Long, CategoryInfo> = cats.getOrPut("$kind:$raw") {
            val info = Names.category(raw)
            insCat.run {
                bindLong(1, ++catId); bindLong(2, source); bindLong(3, kind.toLong()); bindString(4, raw)
                bindString(5, info.name); bindLong(6, if (info.adult) 1 else 0)
                bindLong(7, if ("$kind:$raw" in hidden) 1 else 0)
                executeInsert()
            }
            catId to info
        }

        fun item(
            kind: Int, raw: String, group: String, logo: String, url: String, ext: String, key: String,
            rating: Float = 0f, added: Long = 0, year: Int = 0, ua: String = "", ref: String = "", region: String = "",
            others: List<String> = emptyList(), epg: String = "", newEpisodes: Boolean = false, tmdb: Int = 0,
        ): Long {
            if (kind == Kind.LIVE && Names.isHeader(raw)) return 0
            val (cat, info) = category(kind, group)
            val n = Names.parse(raw, kind, info, region)
            val id = ++itemId
            // The other titles have prefixes and a year too, so they go through the same cleaning.
            val titles = Search.titles(n.name, others.filter { it.isNotEmpty() && it != raw }.map { Names.parse(it, kind).name })
            insItem.run {
                bindLong(1, id); bindLong(2, source); bindLong(3, kind.toLong()); bindLong(4, cat)
                bindString(5, n.name); bindString(6, n.norm); bindString(7, n.region); bindLong(8, n.quality.toLong())
                bindLong(9, (if (n.year > 0) n.year else year).toLong()); bindDouble(10, rating.toDouble()); bindLong(11, added)
                bindLong(12, if (newEpisodes) 1 else 0)
                bindString(13, logo); bindString(14, url); bindString(15, ext); bindString(16, key)
                bindString(17, ua); bindString(18, ref); bindString(19, titles.drop(1).joinToString("\n") { it.replace('\n', ' ') })
                bindString(20, epg); bindString(21, raw); bindLong(22, tmdb.toLong())
                executeInsert()
            }
            insFts.run { bindLong(1, id); bindString(2, Search.index(titles.map(Names::norm))); executeInsert() }
            if (++total % 2000 == 0) status("Zapisuję… $total")
            return id
        }

        fun episode(
            show: String, group: String, logo: String, season: Int, number: Int, title: String,
            url: String, ua: String, ref: String,
        ) {
            val showKey = "$source:show:$group:${Names.norm(show)}"
            val since = firstSeen(url)
            val id = shows.getOrPut(showKey) { item(Kind.SERIES, show, group, logo, "", "", showKey, added = firstSeen(showKey)) }
            // A series that was already on the playlist got a new episode.
            if (since > 0 && since > firstSeen(showKey) && since > (fresh[id] ?: 0)) fresh[id] = since
            insEp.run {
                bindLong(1, ++epId); bindLong(2, source); bindLong(3, id); bindLong(4, season.toLong())
                bindLong(5, number.toLong()); bindString(6, title); bindString(7, url); bindString(8, "$source:$url")
                bindString(9, ua); bindString(10, ref)
                executeInsert()
            }
            if (++total % 2000 == 0) status("Zapisuję… $total")
        }
    }

    companion object {
        /** How long downloaded parts are good for continuing. */
        private const val KEEP = 6 * 3600_000L

        /** Throws an exception with a readable description when the account does not work. */
        fun checkLogin(login: XtreamLogin, ua: String) {
            val info = try {
                JSONObject(Net.text(login.api(), ua)).optJSONObject("user_info")
            } catch (e: org.json.JSONException) {
                null
            } ?: throw IOException("Serwer nie rozpoznaje tego konta")
            if (info.optString("auth") != "1") throw IOException("Zły login lub hasło")
            val status = info.optString("status")
            if (status.isNotEmpty() && status != "null" && !status.equals("Active", true) && !status.equals("Trial", true))
                throw IOException(Health.blockedAccount(status) ?: "Konto nieaktywne ($status)")
        }
    }

}
