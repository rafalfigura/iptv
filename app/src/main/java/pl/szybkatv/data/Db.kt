package pl.szybkatv.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import pl.szybkatv.core.Groups
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Merge
import pl.szybkatv.core.Mix
import pl.szybkatv.core.Names
import pl.szybkatv.core.RowOrder
import pl.szybkatv.R
import pl.szybkatv.Texts
import pl.szybkatv.tr

/**
 * The release workflow reads the number of the database from the line below (.github/release/back.py): a change of it closes the way back to earlier versions.
 * The whole playlist lives in local SQLite. A refresh writes its differences in one transaction, and thanks to WAL
 * the screen keeps reading the previous version of the playlist all the time.
 */
class Db(context: Context) : SQLiteOpenHelper(context, "tv.db", null, 8) {

    override fun onConfigure(db: SQLiteDatabase) {
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) = SCHEMA.forEach(db::execSQL)

    /** The user's playlists, favourites, progress and hidden categories stay. Only the playlist content loads again. */
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        val state = db.rawQuery("PRAGMA table_info(state)", null).map { it.getString(1) }
        if (state.isNotEmpty() && "watch" !in state) db.execSQL("ALTER TABLE state ADD COLUMN watch INTEGER NOT NULL DEFAULT 0")
        neutralNames(db)
        numbered(db)
        if (oldVersion >= 5) return
        if (oldVersion == 2) SCHEMA.filter { "TABLE version(" in it || "TABLE choice(" in it || "INDEX version_n" in it }.forEach(db::execSQL)
        if (oldVersion in 2..4) {
            // Full names from the provider arrive with the next refresh; until then everything that exists stays.
            if (oldVersion < 4) db.execSQL("ALTER TABLE item ADD COLUMN raw TEXT NOT NULL DEFAULT ''")
            db.execSQL("ALTER TABLE item ADD COLUMN tmdb INTEGER NOT NULL DEFAULT 0")
            db.execSQL("UPDATE source SET updated=0")
            return regroup(db)
        }
        val keep = setOf("source", "state", "hidden", "usage", "firstseen", "showlast", "choice")
        val existing = db.rawQuery("SELECT name FROM sqlite_master WHERE type='table'", null).map { it.getString(0) }.toSet()
        for (sql in SCHEMA) {
            val name = Regex("TABLE (\\w+)").find(sql)?.groupValues?.get(1) ?: continue
            if (name in existing && name !in keep) db.execSQL("DROP TABLE $name")
        }
        val kept = existing intersect keep
        for (sql in SCHEMA) if (Regex("TABLE (\\w+)").find(sql)?.groupValues?.get(1) !in kept) db.execSQL(sql)
        db.execSQL("UPDATE source SET updated=0")
    }

    /** Groups of versions get numbers, because sorting a hundred thousand names slowed down every start. */
    private fun numbered(db: SQLiteDatabase) {
        val columns = db.rawQuery("PRAGMA table_info(version)", null).map { it.getString(1) }
        if (columns.isEmpty() || "n" in columns) return
        db.execSQL("ALTER TABLE version ADD COLUMN n INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX version_grp ON version(grp)")
        db.execSQL("UPDATE version SET n=(SELECT MIN(w.item) FROM version w WHERE w.grp=version.grp)")
        db.execSQL("DROP INDEX version_grp")
        SCHEMA.filter { "INDEX version_n" in it }.forEach(db::execSQL)
    }

    /** Old automatic account names change once to neutral ones; names typed by the viewer stay. */
    private fun neutralNames(db: SQLiteDatabase) {
        if (db.rawQuery("PRAGMA table_info(source)", null).map { it.getString(1) }.isEmpty()) return
        val all = db.rawQuery("SELECT id,name FROM source ORDER BY id", null).map { it.getLong(0) to it.getString(1) }
        val names = all.map { it.second }.toMutableList()
        for ((n, s) in all.withIndex()) if (Regex("""IPTV( \d+)?""").matches(s.second)) {
            names[n] = freeName(names)
            db.execSQL("UPDATE source SET name=? WHERE id=${s.first}", arrayOf(names[n]))
        }
    }

    // --- sources ---

    /** Name for an account the viewer has not named: "Konto 1", "Konto 2". */
    fun freeName() = freeName(sources().map { it.name })
    private fun freeName(taken: List<String>) = generateSequence(1) { it + 1 }.map { tr(R.string.account_n, it) }.first { it !in taken }

    fun sources(): List<Source> = readableDatabase.rawQuery(
        "SELECT id,name,xtream,url,user,pass,ua,updated FROM source ORDER BY id", null
    ).map { sourceOf(it) }

    fun source(id: Long): Source? = readableDatabase.rawQuery(
        "SELECT id,name,xtream,url,user,pass,ua,updated FROM source WHERE id=$id", null
    ).map { sourceOf(it) }.firstOrNull()

    private fun sourceOf(c: Cursor) = Source(
        c.getLong(0), c.getString(1), c.getInt(2) == 1, c.getString(3),
        c.getString(4), c.getString(5), c.getString(6), c.getLong(7)
    )

    fun addSource(name: String, xtream: Boolean, url: String, user: String, pass: String, ua: String): Long =
        writableDatabase.insertOrThrow("source", null, ContentValues().apply {
            put("name", name); put("xtream", if (xtream) 1 else 0); put("url", url)
            put("user", user); put("pass", pass); put("ua", ua)
        })

    /** New data of the same account; favourites and history stay, because they do not depend on the address. */
    fun updateSource(id: Long, name: String, xtream: Boolean, url: String, user: String, pass: String, ua: String) {
        writableDatabase.update("source", ContentValues().apply {
            put("name", name); put("xtream", if (xtream) 1 else 0); put("url", url)
            put("user", user); put("pass", pass); put("ua", ua)
        }, "id=$id", null)
    }

    fun categoryCount(source: Long): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM category WHERE source=$source", null).map { it.getInt(0) }.first()

    /** Favourites from playlist [id] and the same item from another playlist, if there is one. */
    fun favouritesOf(id: Long): List<Pair<String, String?>> {
        val twins = twins(readableDatabase, id)
        return readableDatabase.rawQuery("SELECT i.key,i.name FROM state s CROSS JOIN item i ON i.key=s.key WHERE s.fav>0 AND i.source=$id GROUP BY i.key ORDER BY s.fav DESC", null)
            .map { it.getString(1) to twins[it.getString(0)] }
    }

    /** For every watched or favourite item of playlist [id], the key of the same thing on another playlist: a version from the group or an identical name. */
    private fun twins(db: SQLiteDatabase, id: Long): Map<String, String> {
        val out = HashMap<String, String>()
        db.rawQuery("SELECT i.id,i.key,i.kind,i.norm,i.year FROM state s CROSS JOIN item i ON i.key=s.key WHERE i.source=$id AND (s.fav>0 OR s.watch>0 OR s.played>0 OR s.pos>0 OR s.seen=1)", null)
            .map { arrayOf(it.getLong(0), it.getString(1), it.getInt(2), it.getString(3), it.getInt(4)) }.forEach { (item, key, kind, norm, year) ->
                val twin = db.rawQuery("SELECT o.key FROM version v JOIN version w ON w.grp=v.grp JOIN item o ON o.id=w.item WHERE v.item=$item AND o.source<>$id ORDER BY w.rank LIMIT 1", null).map { it.getString(0) }.firstOrNull()
                    ?: db.rawQuery("SELECT key FROM item WHERE kind=$kind AND source<>$id AND norm=? AND (year=$year OR year=0 OR $year=0) ORDER BY id LIMIT 1", arrayOf(norm as String)).map { it.getString(0) }.firstOrNull()
                if (twin != null) out[key as String] = twin
            }
        return out
    }

    /** Deletes a playlist together with its history. Favourites and the stopping point move to the same thing on another playlist. */
    fun deleteSource(id: Long) {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            for ((from, to) in twins(db, id)) {
                ensure(db, to)
                // Position and length go together, from the version watched later.
                db.execSQL("UPDATE state SET pos=(SELECT o.pos FROM state o WHERE o.key=?),dur=(SELECT o.dur FROM state o WHERE o.key=?) WHERE key=? AND played<(SELECT o.played FROM state o WHERE o.key=?)", arrayOf(from, from, to, from))
                db.execSQL("UPDATE state SET fav=MAX(fav,(SELECT o.fav FROM state o WHERE o.key=?)),seen=MAX(seen,(SELECT o.seen FROM state o WHERE o.key=?)),played=MAX(played,(SELECT o.played FROM state o WHERE o.key=?)),watch=MAX(watch,(SELECT o.watch FROM state o WHERE o.key=?)) WHERE key=?", arrayOf(from, from, from, from, to))
            }
            // Every key starts with the playlist number and a colon, and a semicolon is the next character.
            for (t in listOf("state", "showlast", "meta", "choice", "guide")) db.execSQL("DELETE FROM $t WHERE key>='$id:' AND key<'$id;'")
            db.execSQL("DELETE FROM usage WHERE EXISTS(SELECT 1 FROM category c WHERE c.source=$id AND c.kind=usage.kind AND c.raw=usage.raw) AND NOT EXISTS(SELECT 1 FROM category c WHERE c.source<>$id AND c.kind=usage.kind AND c.raw=usage.raw)")
            db.execSQL("DELETE FROM guideurl WHERE source=$id")
            clearSource(db, id)
            db.execSQL("DELETE FROM source WHERE id=$id")
            db.execSQL("DELETE FROM hidden WHERE source=$id")
            db.execSQL("DELETE FROM firstseen WHERE source=$id")
            regroup(db)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
            regrouped()
        }
    }

    fun clearSource(db: SQLiteDatabase, id: Long) {
        val others = db.rawQuery("SELECT 1 FROM item WHERE source<>$id LIMIT 1", null).use { it.moveToFirst() }
        if (others) db.execSQL("DELETE FROM fts WHERE docid IN (SELECT id FROM item WHERE source=$id)")
        else db.execSQL("DELETE FROM fts")
        db.execSQL("DELETE FROM item WHERE source=$id")
        db.execSQL("DELETE FROM episode WHERE source=$id")
        db.execSQL("DELETE FROM category WHERE source=$id")
    }

    // --- versions of the same thing ---

    @Volatile private var cached: Groups? = null

    /** Whether to merge versions of the same title into one tile. */
    var join: () -> Boolean = { true }

    /** After changing the merge setting. */
    fun rejoin() {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try { regroup(db); db.setTransactionSuccessful() } finally { db.endTransaction(); regrouped() }
    }

    /** Call after committing a transaction that changed the groups. */
    fun regrouped() { synchronized(this) { groupsAt++; cached = null }; recount() }
    private var groupsAt = 0
    /** Grows when a playlist or the merging of versions changes, but not with favourites or progress. */
    val edition get() = synchronized(this) { groupsAt }

    /** Answers that need the whole playlist, such as the number of items in every category. They stay until the playlist or hidden categories change. */
    private val counted = HashMap<List<Any>, Any>()
    private var countedAt = 0
    private val counting = java.util.concurrent.ConcurrentHashMap<List<Any>, Any>()
    private fun recount() { synchronized(this) { countedAt++; counted.clear() } }
    @Suppress("UNCHECKED_CAST")
    private fun <T : Any> counted(vararg key: Any, read: () -> T): T {
        val k = key.asList()
        synchronized(this) { counted[k]?.let { return it as T } }
        // Whoever asks while the same thing is being counted in the background waits for that answer instead of counting it again.
        return synchronized(counting.getOrPut(k) { Any() }) {
            val at = synchronized(this) { counted[k]?.let { return it as T }; countedAt }
            // Counted while the playlist was changing, it is good for this one answer only, as with the groups.
            read().also { synchronized(this) { if (at == countedAt) { if (counted.size >= 60) { counted.clear(); counting.clear() }; counted[k] = it } } }
        }
    }
    /** Everything in the query and the settings that decides which items are visible. */
    private fun sieve(q: Query) = listOf(q.regions, q.minQuality, q.adult, off(), strict())

    /** Versions from all accounts, switched off ones too, because progress and favourites are shared with them. For playing and showing use [versions]. */
    fun groups(): Groups = cached ?: synchronized(grouping) { cached ?: read(edition) }
    /** Two threads that need the groups at the same time read them once. */
    private val grouping = Any()
    /** Groups read while they were being changed are good for this one answer, but not for keeping. */
    private fun read(at: Int): Groups = readableDatabase.rawQuery("SELECT item,n FROM version ORDER BY n,rank", null).use { c ->
        val items = LongArray(c.count); val group = LongArray(items.size)
        while (c.moveToNext()) { items[c.position] = c.getLong(0); group[c.position] = c.getLong(1) }
        Groups.sorted(items, group)
    }.also { synchronized(this) { if (at == groupsAt) cached = it } }

    // --- switched off accounts ---

    /** Accounts that are switched off: their items stay in the database but nothing shows or plays them. */
    var off: () -> Set<Long> = { emptySet() }
    /** Accounts showing only items marked with one of the chosen languages, without the unmarked ones. */
    var strict: () -> Set<Long> = { emptySet() }

    /** Which of [ids] belong to accounts that are switched off. */
    private fun asleep(ids: Collection<Long>): Set<Long> {
        val off = off()
        if (off.isEmpty() || ids.isEmpty()) return emptySet()
        return readableDatabase.rawQuery("SELECT id FROM item WHERE id IN (${ids.joinToString(",")}) AND source IN (${off.joinToString(",")})", null).map { it.getLong(0) }.toSet()
    }

    /** Versions from accounts that are switched on, from the best one; when there are none, just [id]. */
    fun versions(id: Long): LongArray {
        val all = groups().versions(id)
        if (all.size < 2) return all
        val asleep = asleep(all.asList())
        return if (asleep.isEmpty()) all else all.filter { it !in asleep }.toLongArray().let { if (it.isEmpty()) longArrayOf(id) else it }
    }

    /** Items from a switched off account give way to the best version from another one; without such a version they are left out. */
    fun awake(ids: LongArray): LongArray {
        val gone = asleep(ids.asList())
        if (gone.isEmpty()) return ids
        val g = groups()
        val asleep = gone + asleep(gone.flatMap { g.versions(it).asList() })
        return ids.toList().mapNotNull { id -> if (id !in gone) id else g.versions(id).firstOrNull { it !in asleep } }.toLongArray()
    }

    private data class Member(val item: Long, val group: String, val rank: Int, val n: Long)

    /** Counts the groups again, inside a transaction of the caller. */
    fun regroup(db: SQLiteDatabase) = store(db, members(db))

    /** The same with the slow part outside of a transaction, so that other writes do not wait for it. */
    fun regroup() {
        val at = synchronized(this) { groupsAt }
        val all = members(readableDatabase)
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        // If the groups have changed in the meantime, for example because an account was deleted, the count starts anew.
        try { store(db, if (synchronized(this) { at == groupsAt }) all else members(db)); db.setTransactionSuccessful() } finally { db.endTransaction(); regrouped() }
    }

    /** Writes only what is different. */
    private fun store(db: SQLiteDatabase, all: List<Member>) {
        val old = HashMap<Long, Member>()
        db.rawQuery("SELECT item,grp,rank,n FROM version", null).use { while (it.moveToNext()) old[it.getLong(0)] = Member(it.getLong(0), it.getString(1), it.getInt(2), it.getLong(3)) }
        db.compileStatement("INSERT OR REPLACE INTO version(item,grp,rank,n) VALUES(?,?,?,?)").use { ins ->
            for (m in all) if (old.remove(m.item) != m) { ins.bindLong(1, m.item); ins.bindString(2, m.group); ins.bindLong(3, m.rank.toLong()); ins.bindLong(4, m.n); ins.executeInsert() }
        }
        for (item in old.keys) db.execSQL("DELETE FROM version WHERE item=$item")
    }

    /** Which items are versions of the same thing. First only title hashes, because on a big playlist full names would not fit in memory. */
    private fun members(db: SQLiteDatabase): List<Member> {
        val from = android.os.SystemClock.elapsedRealtime()
        if (!join()) return emptyList()
        var n = 0
        // Hashes of titles as they look without the letter "ó", because some providers lose it.
        val lost = ArrayList<Long>()
        val (ids, hashes) = db.rawQuery("SELECT i.id,i.kind,i.name,i.norm FROM item i JOIN category c ON c.id=i.cat WHERE c.adult=0", null).use { c ->
            val ids = LongArray(c.count); val hashes = LongArray(c.count)
            while (c.moveToNext()) {
                ids[n] = c.getLong(0); hashes[n] = Merge.hash(c.getInt(1), Merge.title(c.getInt(1), c.getString(2), c.getString(3)))
                Merge.lost(c.getInt(1), c.getString(2))?.let { lost += Merge.hash(c.getInt(1), it); lost += hashes[n] }
                n++
            }
            ids to hashes
        }
        val sorted = hashes.sortedArray()
        // A shortened title found on the list brings in both itself and the whole one.
        val mended = HashSet<Long>()
        for (i in lost.indices step 2) if (sorted.binarySearch(lost[i]) >= 0) { mended += lost[i]; mended += lost[i + 1] }
        val twice = (sorted.indices.filter { it > 0 && sorted[it] == sorted[it - 1] }.map { sorted[it] } + mended).distinct().sorted().toLongArray()
        if (twice.isEmpty()) return emptyList()
        val same = ids.indices.filter { twice.binarySearch(hashes[it]) >= 0 }.map { ids[it] }
        val keys = HashMap<Long, String>()
        val all = same.chunked(500).flatMap { part ->
            db.rawQuery("SELECT id,kind,name,region,quality,year,key,cat,raw,tmdb FROM item WHERE id IN (${part.joinToString(",")})", null).map {
                keys[it.getLong(0)] = it.getString(6)
                Merge.Entry(it.getLong(0), it.getInt(1), it.getString(2), it.getString(3), it.getInt(4), it.getInt(5), it.getLong(7), Names.bare(it.getString(8)), it.getInt(9))
            }
        }
        val chosen = db.rawQuery("SELECT grp,key FROM choice", null).map { it.getString(0) to it.getString(1) }.toMap()
        val group = Merge.keys(all)
        val out = ArrayList<Member>()
        for ((name, versions) in all.groupBy { group.getValue(it.id) }) {
            if (versions.size < 2) continue
            Merge.order(versions, versions.firstOrNull { keys[it.id] == chosen[name] }?.id ?: -1).forEachIndexed { rank, e -> out += Member(e.id, name, rank, versions[0].id) }
        }
        android.util.Log.i("SzybkaTV", "Wersje: ${same.size} pozycji się powtarza na ${ids.size}, ${android.os.SystemClock.elapsedRealtime() - from} ms")
        return out
    }

    /** A manually chosen version becomes the one shown, also after playlists are refreshed. */
    fun choose(id: Long) {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            db.execSQL("INSERT OR REPLACE INTO choice(grp,key) SELECT v.grp,i.key FROM version v JOIN item i ON i.id=v.item WHERE v.item=$id")
            db.execSQL("UPDATE version SET rank=CASE WHEN item=$id THEN 0 ELSE rank+1 END WHERE n=(SELECT n FROM version WHERE item=$id)")
            db.setTransactionSuccessful()
        } finally { db.endTransaction(); regrouped() }
    }

    /** Keys of all versions of this item: favourites and progress are shared by the whole group. */
    private fun family(key: String): List<String> {
        val g = groups()
        if (g.isEmpty) return listOf(key)
        val id = readableDatabase.rawQuery("SELECT id FROM item WHERE key=? LIMIT 1", arrayOf(key)).map { it.getLong(0) }.firstOrNull() ?: return listOf(key)
        if (g.of(id) < 0) return listOf(key)
        return (readableDatabase.rawQuery("SELECT key FROM item WHERE id IN (${g.versions(id).joinToString(",")})", null).map { it.getString(0) } + key).distinct()
    }
    private fun marks(n: Collection<*>) = n.joinToString(",") { "?" }

    /** The version watched last: a series returns to it, because only that one knows the watched episodes. */
    fun continued(id: Long): Long = readableDatabase.rawQuery(
        "SELECT i.id FROM item i JOIN state s ON s.key=i.key WHERE i.id IN (${versions(id).joinToString(",")}) AND s.played>0 ORDER BY s.played DESC LIMIT 1", null
    ).map { it.getLong(0) }.firstOrNull() ?: id

    /** Without items whose other version has already been watched. */
    private fun withoutSeen(ids: LongArray): LongArray {
        val g = groups()
        if (g.isEmpty || ids.isEmpty()) return ids
        val seen = readableDatabase.rawQuery("SELECT i.id FROM state s CROSS JOIN item i ON i.key=s.key WHERE s.played>0 OR s.seen=1", null)
            .map { g.of(it.getLong(0)) }.filter { it >= 0 }.toSet()
        return if (seen.isEmpty()) ids else ids.filter { g.of(it) !in seen }.toLongArray()
    }

    /** How many tiles fewer each category has after merging versions. */
    private fun extra(where: String, args: List<String>): Map<Long, Int> = if (groups().isEmpty) emptyMap() else readableDatabase.rawQuery(
        "SELECT i.cat,COUNT(*)-COUNT(DISTINCT v.n) FROM item i CROSS JOIN version v ON v.item=i.id WHERE $where GROUP BY i.cat", args.toTypedArray()
    ).map { it.getLong(0) to it.getInt(1) }.toMap()

    // --- browsing ---

    /** [few]: another condition already leaves few items, so the category index must not be used instead of it. */
    fun filters(q: Query, args: MutableList<String>, regions: Boolean = true, hidden: Boolean = false, few: Boolean = false): String {
        val off = off()
        // A list of visible categories instead of hidden ones lets the database go straight to them.
        val sb = StringBuilder(" AND ${if (few) "+" else ""}i.cat IN (SELECT id FROM category WHERE ${if (hidden) "1" else "hidden=0"}")
        if (!q.adult) sb.append(" AND adult=0")
        if (off.isNotEmpty()) sb.append(" AND source NOT IN (").append(off.joinToString(",")).append(')')
        sb.append(')')
        val strict = if (q.regions.isEmpty()) emptySet() else strict()
        if (strict.isNotEmpty()) {
            sb.append(" AND (i.region IN (").append(q.regions.joinToString(",") { "?" }).append(") OR i.cat NOT IN (SELECT id FROM category WHERE source IN (").append(strict.joinToString(",")).append(")))")
            args += q.regions
        }
        if (regions && q.regions.isNotEmpty()) {
            // Without a marked language it is not known to be foreign, so such items stay.
            sb.append(" AND i.region IN ('','MULTI',").append(q.regions.joinToString(",") { "?" }).append(')')
            args += q.regions
        }
        if (q.minQuality > 0) sb.append(" AND (i.quality=0 OR i.quality>=").append(q.minQuality).append(')') // without a mark it is not known to be poor quality
        return sb.toString()
    }

    private fun awakeOnly(table: String) = off().let { if (it.isEmpty()) "" else " AND $table.source NOT IN (${it.joinToString(",")})" }

    /**
     * [few] as in [filters]. Without it some versions of SQLite go for every history entry through all films instead of straight to the one with its key,
     * which took minutes on a big playlist.
     */
    fun kinds(q: Query, few: Boolean = false) = (if (few) "+" else "") + if (q.kind == Query.ANY) "i.kind IN (0,1,2)" else "i.kind=${q.kind}"

    /** Non-empty categories in playlist order; hidden ones only on request. */
    fun categories(q: Query, hidden: Boolean = false): List<Category> =
        // Each type is counted once, so going from all types to one of them counts nothing again.
        if (q.kind == Query.ANY) listOf(Kind.LIVE, Kind.MOVIE, Kind.SERIES).flatMap { categories(q.with(it), hidden) }.sortedBy { it.id }
        else counted("categories", q.kind, sieve(q), hidden) { count(q, hidden) }

    private fun count(q: Query, hidden: Boolean): List<Category> {
        val args = ArrayList<String>()
        val where = filters(q, args, hidden = hidden)
        val extra = extra(kinds(q) + where, args)
        return readableDatabase.rawQuery(
            "SELECT c.id,c.name,t.n,c.kind,c.raw,c.hidden,t.pl*2>=t.n FROM (SELECT i.cat AS cat,COUNT(*) AS n,SUM(i.region='PL') AS pl FROM item i WHERE ${kinds(q)}$where GROUP BY i.cat) t " +
                "JOIN category c ON c.id=t.cat ORDER BY c.id", args.toTypedArray()
        ).map { Category(it.getLong(0), it.getString(1), it.getInt(2) - (extra[it.getLong(0)] ?: 0), it.getInt(3), it.getString(4), it.getInt(5) == 1, it.getInt(6) == 1) }
    }

    /** Categories of which the screen shows less than half: the name, how many are on the playlist, how many are visible and what disappeared. */
    fun shrunk(q: Query): List<String> {
        val shown = categories(q, hidden = true).associateBy { it.id }
        val before = categories(Query(Query.ANY, Query.ALL, emptySet(), 0, 0, true))
        val raw = readableDatabase.rawQuery("SELECT cat,COUNT(*) FROM item GROUP BY cat", null).map { it.getLong(0) to it.getInt(1) }.toMap()
        return before.mapNotNull { c ->
            val all = raw[c.id] ?: 0
            val n = shown[c.id]?.count ?: 0
            if (n * 2 >= all) null else "${c.name}: na liście $all, widać $n (połączone wersje ${all - c.count}, język, jakość lub dla dorosłych ${c.count - n})"
        }
    }

    /** Categories of the same name, one from each playlist. */
    fun categoryIds(kind: Int, raw: String): List<Long> = readableDatabase.rawQuery("SELECT id FROM category WHERE kind=$kind AND raw=?", arrayOf(raw)).map { it.getLong(0) }

    /** Identifiers only; full rows are fetched just for the visible part. */
    fun ids(q: Query, limit: Int = -1): LongArray {
        // Playlist order: channel, film, series and again, otherwise films would come after thousands of channels.
        if (q.kind == Query.ANY && q.category == Query.ALL && q.sort == Query.SORT_LIST)
            return Mix.interleave(listOf(Kind.LIVE, Kind.MOVIE, Kind.SERIES).map { ids(q.with(it), limit) })
        if (q.category == Query.ADDED) return addedIds(q, 30, if (limit < 0) 500 else limit)
        val args = ArrayList<String>()
        // Items from switched off accounts drop out only below, so there is no limit before that.
        val all = off().isNotEmpty()
        val sql = when {
            q.category == Query.FAVOURITES || q.category == Query.WATCH ->
                "SELECT i.id FROM state s CROSS JOIN item i ON i.key=s.key WHERE s.${if (q.category == Query.WATCH) "watch" else "fav"}>0 AND ${kinds(q, few = true)}" +
                    (if (q.adult) "" else " AND i.cat NOT IN (SELECT id FROM category WHERE adult=1)") + " GROUP BY i.key ORDER BY s.${if (q.category == Query.WATCH) "watch" else "fav"} DESC,i.id"
            q.category == Query.RECENT ->
                "SELECT i.id FROM state s CROSS JOIN item i ON i.key=s.key WHERE s.played>0 AND ${kinds(q, few = true)}" +
                    (if (q.adult) "" else " AND i.cat NOT IN (SELECT id FROM category WHERE adult=1)") + " GROUP BY i.key ORDER BY s.played DESC" + if (all) "" else " LIMIT ${wider(if (limit < 0) 100 else limit)}"
            else -> "SELECT i.id FROM item i WHERE ${kinds(q)}" +
                (if (q.category >= 0) " AND i.cat=${q.category}" else "") + filters(q, args) + order(q.sort)
        }
        val out = readableDatabase.rawQuery(if (limit < 0 || " LIMIT " in sql || all && q.category < Query.ALL) sql else "$sql LIMIT ${wider(limit)}", args.toTypedArray()).use { c ->
            LongArray(c.count) { c.moveToNext(); c.getLong(0) }
        }
        // Recently played holds the version that was really watched.
        return groups().merged(if (q.category < Query.ALL) awake(out) else out, first = q.category == Query.RECENT).cut(if (limit < 0 && q.category == Query.RECENT) 100 else limit)
    }

    /** A reserve for versions that disappear after merging. */
    private fun wider(limit: Int) = if (groups().isEmpty) limit else limit * 3
    private fun LongArray.cut(limit: Int) = if (limit in 0 until size) copyOf(limit) else this

    private fun order(sort: Int) = when (sort) {
        Query.SORT_NAME -> " ORDER BY i.norm"
        Query.SORT_NEWEST -> " ORDER BY i.added DESC,i.year DESC,i.id"
        Query.SORT_RATING -> " ORDER BY i.rating DESC,i.id"
        else -> " ORDER BY i.id"
    }

    /** State shared by all versions: the position from the one watched last, while the whole group is a favourite. */
    private class Shared(val fav: Boolean, val pos: Long, val dur: Long, val last: String, val watch: Boolean)

    private fun shared(ids: List<Long>): Map<Long, Shared> {
        val g = groups()
        val mine = ids.filter { g.of(it) >= 0 }
        if (mine.isEmpty()) return emptyMap()
        val rows = readableDatabase.rawQuery(
            "SELECT i.id,s.fav,s.pos,s.dur,IFNULL(l.last,''),s.watch FROM item i JOIN state s ON s.key=i.key LEFT JOIN showlast l ON l.key=i.key " +
                "WHERE i.id IN (${mine.flatMap { g.versions(it).asList() }.distinct().joinToString(",")}) ORDER BY s.played DESC", null
        ).map { g.of(it.getLong(0)) to Shared(it.getLong(1) > 0, it.getLong(2), it.getLong(3), it.getString(4), it.getLong(5) > 0) }.groupBy({ it.first }, { it.second })
        return mine.mapNotNull { id -> rows[g.of(id)]?.let { r -> id to Shared(r.any { it.fav }, r[0].pos, r[0].dur, r[0].last, r.any { it.watch }) } }.toMap()
    }

    fun items(ids: List<Long>): List<Item> = shared(ids).let { shared -> readableDatabase.rawQuery(
        "SELECT i.id,i.source,i.kind,i.name,i.region,i.quality,i.year,i.rating,i.logo,i.url,i.ext,i.key,i.ua,i.ref," +
            "IFNULL(s.fav,0),IFNULL(s.pos,0),IFNULL(s.dur,0),i.added,i.neweps,IFNULL(l.last,''),i.alt,i.tmdb,IFNULL(s.watch,0) FROM item i LEFT JOIN state s ON s.key=i.key LEFT JOIN showlast l ON l.key=i.key " +
            "WHERE i.id IN (${ids.joinToString(",")})", null
    ).map {
        val s = shared[it.getLong(0)]
        Item(
            it.getLong(0), it.getLong(1), it.getInt(2), it.getString(3), it.getString(4), it.getInt(5),
            it.getInt(6), it.getFloat(7), it.getString(8), it.getString(9), it.getString(10), it.getString(11),
            it.getString(12), it.getString(13), s?.fav ?: (it.getLong(14) > 0), s?.pos ?: it.getLong(15), s?.dur ?: it.getLong(16),
            it.getLong(17), it.getInt(18) == 1, s?.last ?: it.getString(19), it.getString(20).split('\n').filter { t -> t.isNotEmpty() }, it.getInt(21),
            watch = s?.watch ?: (it.getLong(22) > 0)
        )
    } }

    fun itemsInOrder(ids: List<Long>): List<Item> {
        if (ids.isEmpty()) return emptyList()
        val byId = items(ids).associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    // --- Start tab ---

    /** Those of the channels with these keys that the viewer can see, as key and item. */
    fun channels(keys: Collection<String>, f: Query): List<Pair<String, Station>> = keys.chunked(400).flatMap { part ->
        val args = ArrayList(part)
        readableDatabase.rawQuery("SELECT i.key,i.id,i.name,i.region,i.logo FROM item i WHERE i.key IN (${marks(part)}) AND +i.kind=0" + filters(f, args, few = true), args.toTypedArray())
            .map { it.getString(0) to Station(it.getLong(1), it.getString(2), it.getString(3), it.getString(4)) }
    }
    class Station(val id: Long, val name: String, val region: String, val logo: String)

    /** Keys of all channels the viewer can see. */
    fun channelKeys(f: Query): Set<String> {
        val args = ArrayList<String>()
        return readableDatabase.rawQuery("SELECT i.key FROM item i WHERE i.kind=0" + filters(f, args), args.toTypedArray()).map { it.getString(0) }.toSet()
    }

    /** Identifiers of the channels with these keys. */
    fun channelIds(keys: Set<String>): Set<Long> = readableDatabase.rawQuery("SELECT id,key FROM item WHERE kind=0", null)
        .use { c -> HashSet<Long>().also { while (c.moveToNext()) if (c.getString(1) in keys) it += c.getLong(0) } }

    /** The TV guide has its own file since 0.1.5. The empty tables stay, because earlier versions, to which one can go back, fill them again. */
    fun dropOldGuide(): Boolean {
        if (readableDatabase.rawQuery("SELECT 1 FROM programme LIMIT 1", null).use { !it.moveToFirst() }) return false
        writableDatabase.execSQL("DELETE FROM programme"); writableDatabase.execSQL("DELETE FROM guide")
        return true
    }

    /** Also when its category or account is hidden now. */
    fun keyed(key: String): Item? = readableDatabase.rawQuery("SELECT id FROM item WHERE key=? LIMIT 1", arrayOf(key)).map { it.getLong(0) }.firstOrNull()?.let(::item)

    /** The current identifier of the item with the given key, if it passes the filters. */
    fun idOf(key: String, kind: Int, f: Query): Long? {
        val args = arrayListOf(key)
        return readableDatabase.rawQuery(
            "SELECT i.id FROM item i WHERE i.key=? AND +i.kind=$kind" + filters(f, args, few = true) + " LIMIT 1", args.toTypedArray()
        ).map { it.getLong(0) }.firstOrNull()
    }

    private val unwatched = " AND NOT EXISTS(SELECT 1 FROM state s WHERE s.key=i.key AND (s.played>0 OR s.seen=1))"

    /** Candidates for a random pick: preferably with a poster and a rating of 6 or more, and when there are none, ever wider. */
    fun unwatched(kind: Int, f: Query): LongArray = WIDER.firstNotNullOfOrNull { unwatched(kind, f, it).takeIf { l -> l.isNotEmpty() } } ?: LongArray(0)

    private fun unwatched(kind: Int, f: Query, extra: String): LongArray {
        val args = ArrayList<String>()
        val ids = readableDatabase.rawQuery(
            "SELECT i.id FROM item i WHERE i.kind=$kind" + filters(f, args) + extra + unwatched, args.toTypedArray()
        ).use { c -> LongArray(c.count) { c.moveToNext(); c.getLong(0) } }
        return withoutSeen(groups().merged(ids))
    }

    /**
     * The same for a single pick, other than [without]: from a few categories drawn by their size, because reading a quarter of a million items
     * for one of them took seconds. Only when they have nothing is the whole playlist read.
     */
    fun draw(kind: Int, f: Query, without: Long?): LongArray {
        val all = categories(f.with(kind)).filter { it.count > 0 }
        if (all.isEmpty()) return LongArray(0)
        val some = all.sortedByDescending { Math.log(1 - Math.random()) / it.count }.take(DRAWN)
        for (extra in WIDER) for (c in some) unwatched(kind, f, " AND i.cat=${c.id}$extra").filter { it != without }.let { if (it.isNotEmpty()) return it.toLongArray() }
        return if (all.size <= DRAWN) LongArray(0) else unwatched(kind, f).filter { it != without }.toLongArray()
    }

    /** From the most watched categories; without history the best rated among the newest. */
    fun recommendedIds(f: Query, without: List<Long>, limit: Int): List<Long> =
        withoutSeen(groups().merged(recommended(f, without, wider(limit)).toLongArray())).take(limit)

    private fun recommended(f: Query, without: List<Long>, limit: Int): List<Long> {
        val cats = readableDatabase.rawQuery(
            "SELECT i.cat FROM state s CROSS JOIN item i ON i.key=s.key WHERE s.played>0 AND +i.kind IN (1,2)${awakeOnly("i")} " +
                "GROUP BY i.cat ORDER BY COUNT(*) DESC,MAX(s.played) DESC LIMIT 5", null
        ).map { it.getLong(0) }
        val skip = if (without.isEmpty()) "" else " AND i.id NOT IN (${without.joinToString(",")})"
        if (cats.isNotEmpty()) {
            val args = ArrayList<String>()
            val ids = readableDatabase.rawQuery(
                "SELECT i.id FROM item i WHERE i.kind IN (1,2) AND i.cat IN (${cats.joinToString(",")})" + filters(f, args) +
                    skip + unwatched + " ORDER BY i.rating DESC,i.added DESC,i.id LIMIT $limit", args.toTypedArray()
            ).map { it.getLong(0) }
            if (ids.isNotEmpty()) return ids
        }
        val args = ArrayList<String>()
        return readableDatabase.rawQuery(
            "SELECT id FROM (SELECT i.id AS id,i.rating AS r FROM item i WHERE i.kind IN (1,2)" + filters(f, args) +
                skip + unwatched + " ORDER BY i.added DESC,i.year DESC LIMIT 200) ORDER BY r DESC LIMIT $limit", args.toTypedArray()
        ).map { it.getLong(0) }
    }

    /** New items from the last [days] days, newest first. */
    fun addedIds(q: Query, days: Int, limit: Int): LongArray = counted("added", q.kind, sieve(q), days, limit, System.currentTimeMillis() / 3_600_000) { added(q, days, limit) }

    private fun added(q: Query, days: Int, limit: Int): LongArray {
        val now = System.currentTimeMillis() / 1000
        val args = ArrayList<String>()
        val kinds = if (q.kind == Query.ANY) "+i.kind IN (1,2)" else "+i.kind=${q.kind}"
        return readableDatabase.rawQuery(
            "SELECT i.id FROM item i WHERE i.added>${now - days * 86400L} AND i.added<=${now + 86400} AND $kinds" +
                filters(q, args, few = true) + " ORDER BY i.added DESC,i.id DESC LIMIT ${wider(limit)}", args.toTypedArray()
        ).use { c -> LongArray(c.count) { c.moveToNext(); c.getLong(0) } }.let { groups().merged(it).cut(limit) }
    }

    /** Categories in the [mode] order from [RowOrder]. With all types at once they interleave, so that films are not below hundreds of channels. */
    fun orderedCategories(q: Query, mode: Int, hidden: Boolean = false): List<Category> {
        val all = categories(q, hidden)
        fun mixed(l: List<Category>) = RowOrder.mix(l.groupBy { it.kind }.toSortedMap().values.toList())
        return when (mode) {
            RowOrder.NAME -> { val c = java.text.Collator.getInstance(Texts.locale); all.map { c.getCollationKey(it.name) to it }.sortedBy { it.first }.map { it.second } }
            RowOrder.LIST -> mixed(all)
            RowOrder.NEWEST -> {
                val at = counted("newest", q.kind) {
                    readableDatabase.rawQuery("SELECT i.cat,MAX(i.added) FROM item i WHERE ${kinds(q)} AND i.added<=${System.currentTimeMillis() / 1000 + 86400} GROUP BY i.cat", null)
                        .map { it.getLong(0) to it.getLong(1) }.toMap()
                }
                all.sortedByDescending { at[it.id] ?: 0 }
            }
            else -> {
                val used = readableDatabase.rawQuery("SELECT c.id,u.n FROM usage u JOIN category c ON c.kind=u.kind AND c.raw=u.raw", null)
                    .map { it.getLong(0) to it.getInt(1) }.toMap()
                val (known, rest) = all.sortedByDescending { it.count }.partition { (used[it.id] ?: 0) > 0 }
                val (polish, other) = rest.partition { it.polish }
                known.sortedByDescending { used[it.id] } + mixed(polish) + mixed(other)
            }
        }
    }

    /** All categories, hidden ones too, for the selection screen: name, number of items and whether hidden. */
    fun allCategories(kind: Int): List<Pair<Category, Boolean>> = extra("i.kind=$kind", emptyList()).let { extra -> readableDatabase.rawQuery(
        "SELECT c.id,c.name,(SELECT COUNT(*) FROM item i WHERE i.kind=c.kind AND i.cat=c.id),c.kind,c.hidden FROM category c WHERE c.kind=$kind${awakeOnly("c")} ORDER BY c.id", null
    ).map { Category(it.getLong(0), it.getString(1), it.getInt(2) - (extra[it.getLong(0)] ?: 0), it.getInt(3)) to (it.getInt(4) == 1) } }

    /**
     * The numbers of [ids] are turned into names before waiting for a running import, because after it the same number can be another category.
     */
    fun setHidden(ids: Collection<Long>, hidden: Boolean) {
        val names = ids.chunked(500).flatMap { some -> readableDatabase.rawQuery("SELECT source,kind,raw FROM category WHERE id IN (${some.joinToString(",")})", null).map { arrayOf<Any>(it.getLong(0), it.getInt(1), it.getString(2)) } }
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            for (n in names) {
                if (hidden) db.execSQL("INSERT OR IGNORE INTO hidden(source,kind,raw) VALUES(?,?,?)", n)
                else db.execSQL("DELETE FROM hidden WHERE source=? AND kind=? AND raw=?", n)
                db.execSQL("UPDATE category SET hidden=${if (hidden) 1 else 0} WHERE source=? AND kind=? AND raw=?", n)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
            recount()
        }
    }

    fun categoryOf(item: Long): Category? = readableDatabase.rawQuery(
        "SELECT c.id,c.name,c.kind FROM item i JOIN category c ON c.id=i.cat WHERE i.id=$item", null
    ).map { Category(it.getLong(0), it.getString(1), 0, it.getInt(2)) }.firstOrNull()

    /** Deletes a history entry together with the progress, and for a series the progress of its episodes too. Favourites and "watched" stay. */
    fun forgetPlayed(keys: List<String>) {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            for (key in keys.flatMap(::family)) {
                db.execSQL("UPDATE state SET played=0,pos=0 WHERE key=? OR key IN (SELECT e.key FROM episode e JOIN item i ON i.id=e.show WHERE i.key=?)", arrayOf(key, key))
                db.execSQL("DELETE FROM showlast WHERE key=?", arrayOf(key))
            }
            db.setTransactionSuccessful()
        } finally { db.endTransaction() }
    }

    fun setLastEpisode(show: String, text: String) =
        writableDatabase.execSQL("INSERT OR REPLACE INTO showlast(key,last) VALUES(?,?)", arrayOf(show, text))

    fun item(id: Long): Item? = items(listOf(id)).firstOrNull()

    /** Languages present on the playlists with the number of items. */
    fun regions(): List<Pair<String, Int>> = readableDatabase.rawQuery(
        "SELECT region,COUNT(*) FROM item i WHERE 1${awakeOnly("i")} GROUP BY region ORDER BY COUNT(*) DESC", null
    ).map { it.getString(0) to it.getInt(1) }

    fun counts(source: Long): IntArray {
        val out = IntArray(3)
        readableDatabase.rawQuery("SELECT kind,COUNT(*) FROM item WHERE source=$source GROUP BY kind", null)
            .map { out[it.getInt(0)] = it.getInt(1) }
        return out
    }

    fun episodes(show: Long): List<Episode> = readableDatabase.rawQuery(
        "SELECT e.season,e.number,e.title,e.url,e.key,e.ua,e.ref,IFNULL(s.pos,0),IFNULL(s.dur,0),IFNULL(s.seen,0),IFNULL(s.played,0) " +
            "FROM episode e LEFT JOIN state s ON s.key=e.key WHERE e.show=$show ORDER BY e.season=0,e.season,e.number", null
    ).map {
        Episode(
            it.getInt(0), it.getInt(1), it.getString(2), it.getString(3), it.getString(4), it.getString(5),
            it.getString(6), it.getLong(7), it.getLong(8), it.getInt(9) == 1, it.getLong(10)
        )
    }

    // --- user state (survives a playlist refresh) ---

    fun played(key: String): Long = family(key).let { all ->
        readableDatabase.rawQuery("SELECT IFNULL(MAX(played),0) FROM state WHERE key IN (${marks(all)})", all.toTypedArray()).map { it.getLong(0) }.first() }

    /** Progress of many episodes at once. */
    fun states(keys: List<String>): Map<String, Triple<Long, Long, Boolean>> {
        val out = HashMap<String, Triple<Long, Long, Boolean>>()
        for (part in keys.chunked(500)) readableDatabase.rawQuery("SELECT key,pos,dur,seen FROM state WHERE key IN (${part.joinToString(",") { "?" }})", part.toTypedArray())
            .map { out[it.getString(0)] = Triple(it.getLong(1), it.getLong(2), it.getInt(3) == 1) }
        return out
    }

    /** When each episode was last watched. */
    fun playedAt(keys: List<String>): Map<String, Long> = keys.chunked(500).flatMap { part ->
        readableDatabase.rawQuery("SELECT key,played FROM state WHERE played>0 AND key IN (${marks(part)})", part.toTypedArray()).map { it.getString(0) to it.getLong(1) }
    }.toMap()

    fun state(key: String): Triple<Long, Long, Boolean> = family(key).let { all -> readableDatabase.rawQuery(
        "SELECT pos,dur,seen FROM state WHERE key IN (${marks(all)}) ORDER BY played DESC", all.toTypedArray()
    ).map { Triple(it.getLong(0), it.getLong(1), it.getInt(2) == 1) }.firstOrNull() ?: Triple(0L, 0L, false) }

    private fun ensure(db: SQLiteDatabase, key: String) =
        db.execSQL("INSERT OR IGNORE INTO state(key) VALUES(?)", arrayOf(key))

    fun favourites(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM state WHERE fav>0", null).map { it.getInt(0) }.first()

    /** Stores the moment of adding, because the order depends on it; older entries have 1 and stand at the end. */
    fun setFavourite(key: String, fav: Boolean) {
        val db = writableDatabase
        ensure(db, key)
        if (fav) db.execSQL("UPDATE state SET fav=? WHERE key=?", arrayOf<Any>(System.currentTimeMillis(), key))
        else family(key).let { all -> db.execSQL("UPDATE state SET fav=0 WHERE key IN (${marks(all)})", all.toTypedArray()) }
    }

    /** "To watch": works like favourites, by key and shared by all versions. */
    fun setWatch(key: String, on: Boolean) {
        val db = writableDatabase
        ensure(db, key)
        if (on) db.execSQL("UPDATE state SET watch=? WHERE key=?", arrayOf<Any>(System.currentTimeMillis(), key))
        else family(key).let { all -> db.execSQL("UPDATE state SET watch=0 WHERE key IN (${marks(all)})", all.toTypedArray()) }
    }

    private fun isWatch(key: String) = family(key).let { all ->
        readableDatabase.rawQuery("SELECT 1 FROM state WHERE watch>0 AND key IN (${marks(all)}) LIMIT 1", all.toTypedArray()).use { it.moveToFirst() } }

    /**
     * After something is watched to the end, removes [key] from "To watch" and says whether anything was removed. A film goes at once, a series
     * when all its [episodes] are watched (without specials). A series watched for the second time has them all watched from the start,
     * so then ([first] = false) only its last episode counts, that is [ended].
     */
    fun dropWatched(key: String, ended: String = key, episodes: List<String>? = null, first: Boolean = true): Boolean {
        if (!isWatch(key)) return false
        if (episodes != null) {
            if (episodes.isEmpty() || !first && ended != episodes.last()) return false
            val seen = states(episodes)
            if (episodes.any { seen[it]?.third != true }) return false
        }
        setWatch(key, false)
        return true
    }

    fun markPlayed(key: String) {
        val db = writableDatabase
        ensure(db, key)
        db.execSQL("UPDATE state SET played=? WHERE key=?", arrayOf<Any>(System.currentTimeMillis(), key))
        val cat = db.rawQuery("SELECT c.kind,c.raw FROM item i JOIN category c ON c.id=i.cat WHERE i.key=? LIMIT 1", arrayOf(key))
            .map { arrayOf<Any>(it.getInt(0), it.getString(1)) }.firstOrNull() ?: return
        db.execSQL("INSERT OR IGNORE INTO usage(kind,raw,n) VALUES(?,?,0)", cat)
        db.execSQL("UPDATE usage SET n=n+1 WHERE kind=? AND raw=?", cat)
    }

    /** Null when it is not the end yet; after watching to the end says whether it was the first time. [undo] removes the mark when the film was rewound before the threshold. */
    fun saveProgress(key: String, pos: Long, dur: Long, undo: Boolean = false): Boolean? {
        val db = writableDatabase
        ensure(db, key)
        val done = pl.szybkatv.core.Seek.done(pos, dur)
        val before = done && states(listOf(key))[key]?.third == true
        db.execSQL(
            "UPDATE state SET pos=?,dur=?,seen=${if (undo && !done) "MIN" else "MAX"}(seen,?) WHERE key=?",
            arrayOf<Any>(if (done) 0 else pos, dur, if (done) 1 else 0, key)
        )
        return if (done) !before else null
    }

    /** Progress of the last episode of a series; does not mark the series as watched. */
    fun saveShowProgress(key: String, pos: Long, dur: Long) {
        val db = writableDatabase
        ensure(db, key)
        db.execSQL("UPDATE state SET pos=?,dur=? WHERE key=?", arrayOf<Any>(pos, dur, key))
    }

    fun hideCategory(id: Long) = setHidden(listOf(id), true)

    /** Categories of playlist [source] as "kind:raw name" with their numbers. */
    fun categoryKeys(source: Long): Map<String, Long> = readableDatabase.rawQuery("SELECT kind,raw,id FROM category WHERE source=$source", null).map { "${it.getInt(0)}:${it.getString(1)}" to it.getLong(2) }.toMap()
    /** Hidden categories, also those that are not on the playlist now. */
    fun hiddenKeys(source: Long): Set<String> = readableDatabase.rawQuery("SELECT kind,raw FROM hidden WHERE source=$source", null).map { "${it.getInt(0)}:${it.getString(1)}" }.toSet()

    /** Replaces the hidden categories of the given playlists; an exception from [also] takes everything back. */
    fun replaceHidden(all: Map<Long, Set<String>>, also: () -> Unit) {
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            for ((source, keys) in all) {
                db.execSQL("DELETE FROM hidden WHERE source=$source")
                for (k in keys) db.execSQL("INSERT OR IGNORE INTO hidden(source,kind,raw) VALUES(?,?,?)", arrayOf<Any>(source, k.substringBefore(':').toInt(), k.substringAfter(':')))
                db.execSQL("UPDATE category SET hidden=EXISTS(SELECT 1 FROM hidden h WHERE h.source=category.source AND h.kind=category.kind AND h.raw=category.raw) WHERE source=$source")
            }
            also()
            db.setTransactionSuccessful()
        } finally { db.endTransaction(); recount() }
    }

    fun hiddenCount(): Int = readableDatabase.rawQuery("SELECT COUNT(*) FROM hidden", null).map { it.getInt(0) }.first()

    fun unhideAll() {
        writableDatabase.execSQL("DELETE FROM hidden")
        writableDatabase.execSQL("UPDATE category SET hidden=0")
        recount()
    }

    inline fun <T> Cursor.map(f: (Cursor) -> T): List<T> = use {
        val out = ArrayList<T>(it.count)
        while (it.moveToNext()) out += f(it)
        out
    }

    companion object {
        /** Conditions for a random pick, from the narrowest. */
        private val WIDER = listOf(" AND i.logo<>'' AND i.rating>=6", " AND i.logo<>''", "")
        private const val DRAWN = 6

        val SCHEMA = listOf(
            "CREATE TABLE source(id INTEGER PRIMARY KEY AUTOINCREMENT,name TEXT NOT NULL,xtream INTEGER NOT NULL,url TEXT NOT NULL,user TEXT NOT NULL,pass TEXT NOT NULL,ua TEXT NOT NULL,updated INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE category(id INTEGER PRIMARY KEY,source INTEGER NOT NULL,kind INTEGER NOT NULL,raw TEXT NOT NULL,name TEXT NOT NULL,adult INTEGER NOT NULL,hidden INTEGER NOT NULL)",
            "CREATE TABLE hidden(source INTEGER NOT NULL,kind INTEGER NOT NULL,raw TEXT NOT NULL,PRIMARY KEY(source,kind,raw))",
            "CREATE TABLE item(id INTEGER PRIMARY KEY,source INTEGER NOT NULL,kind INTEGER NOT NULL,cat INTEGER NOT NULL,name TEXT NOT NULL,norm TEXT NOT NULL,region TEXT NOT NULL,quality INTEGER NOT NULL,year INTEGER NOT NULL,rating REAL NOT NULL,added INTEGER NOT NULL,neweps INTEGER NOT NULL,logo TEXT NOT NULL,url TEXT NOT NULL,ext TEXT NOT NULL,key TEXT NOT NULL,ua TEXT NOT NULL,ref TEXT NOT NULL,alt TEXT NOT NULL,epg TEXT NOT NULL,raw TEXT NOT NULL,tmdb INTEGER NOT NULL)",
            "CREATE INDEX item_browse ON item(kind,cat,region,quality)",
            "CREATE INDEX item_key ON item(key)",
            "CREATE TABLE episode(id INTEGER PRIMARY KEY,source INTEGER NOT NULL,show INTEGER NOT NULL,season INTEGER NOT NULL,number INTEGER NOT NULL,title TEXT NOT NULL,url TEXT NOT NULL,key TEXT NOT NULL,ua TEXT NOT NULL,ref TEXT NOT NULL)",
            "CREATE INDEX episode_show ON episode(show,season,number)",
            "CREATE TABLE state(key TEXT PRIMARY KEY,fav INTEGER NOT NULL DEFAULT 0,played INTEGER NOT NULL DEFAULT 0,pos INTEGER NOT NULL DEFAULT 0,dur INTEGER NOT NULL DEFAULT 0,seen INTEGER NOT NULL DEFAULT 0,watch INTEGER NOT NULL DEFAULT 0)",
            "CREATE INDEX item_added ON item(added)",
            "CREATE VIRTUAL TABLE fts USING fts4(norm)",
            // List of words in the index, from which the typo dictionary is built.
            "CREATE VIRTUAL TABLE terms USING fts4aux(fts)",
            // How many times something was started from a category; by name, because identifiers change on refresh.
            "CREATE TABLE usage(kind INTEGER NOT NULL,raw TEXT NOT NULL,n INTEGER NOT NULL,PRIMARY KEY(kind,raw))",
            // When a playlist item appeared for the first time; 0 is the first import.
            "CREATE TABLE firstseen(hash INTEGER PRIMARY KEY,source INTEGER NOT NULL,at INTEGER NOT NULL)",
            "CREATE TABLE guide(key TEXT NOT NULL,src INTEGER NOT NULL,channel TEXT NOT NULL,PRIMARY KEY(key,src))",
            "CREATE TABLE programme(src INTEGER NOT NULL,channel TEXT NOT NULL,start INTEGER NOT NULL,stop INTEGER NOT NULL,title TEXT NOT NULL,descr TEXT NOT NULL)",
            "CREATE INDEX programme_at ON programme(src,channel,start)",
            "CREATE TABLE guideurl(source INTEGER NOT NULL,url TEXT NOT NULL,PRIMARY KEY(source,url))",
            // Versions of the same thing (only groups of at least two) and the version chosen manually.
            "CREATE TABLE version(item INTEGER PRIMARY KEY,grp TEXT NOT NULL,rank INTEGER NOT NULL,n INTEGER NOT NULL DEFAULT 0)",
            "CREATE INDEX version_n ON version(n,rank)",
            "CREATE TABLE choice(grp TEXT PRIMARY KEY,key TEXT NOT NULL)",
            "CREATE TABLE showlast(key TEXT PRIMARY KEY,last TEXT NOT NULL)",
            // Descriptions and cast of items somebody has already looked at on screen.
            "CREATE TABLE meta(key TEXT PRIMARY KEY,plot TEXT NOT NULL,line TEXT NOT NULL,people TEXT NOT NULL,peoplefold TEXT NOT NULL,poster TEXT NOT NULL,at INTEGER NOT NULL)",
        )
    }
}
