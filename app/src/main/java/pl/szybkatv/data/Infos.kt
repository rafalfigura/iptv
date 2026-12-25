package pl.szybkatv.data

import org.json.JSONException
import pl.szybkatv.core.DiskCache
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Names
import pl.szybkatv.core.Search
import java.io.IOException

class Info(val plot: String, val line: String, val people: List<Person>, val poster: String)

/**
 * Description, genre and cast: first from the database, then from TMDB and from the playlist server. Whatever is missing stays empty.
 * [later] stores without holding up the caller: a write waits for a running import, and somebody is looking at the screen.
 */
class Infos(private val db: Db, private val tmdb: Tmdb, private val later: (() -> Unit) -> Unit) {
    /** Stored earlier, no network. */
    fun saved(key: String): Info? = db.readableDatabase.rawQuery(
        "SELECT plot,line,people,poster FROM meta WHERE key=? AND at>${System.currentTimeMillis() - 30 * DiskCache.DAY}", arrayOf(key)
    ).use { c -> if (c.moveToFirst()) Info(c.getString(0), c.getString(1), Person.list(c.getString(2)), c.getString(3)) else null }

    /** Call on a network thread. */
    /** [known] is the server's answer when the caller has already asked it; [asked] says that it did, also in vain. */
    fun load(i: Item, known: Details? = null, asked: Boolean = false): Info? {
        if (i.kind == Kind.LIVE) return null
        val old = saved(i.key)
        // Cast stored without photos is asked about once more; the answer is usually still on disk.
        if (old != null && (!tmdb.enabled || old.people.none { it.id > 0 && it.photo == null })) return old
        var blocked = false
        val a = try { (listOf(i.name) + i.others).firstNotNullOfOrNull { tmdb.about(i.kind, it, i.year, i.number) } } catch (e: Vpn.Blocked) { blocked = true; null }
        if (old != null && a?.people.isNullOrEmpty()) return old
        val source = db.source(i.source)
        val x = if (known != null) known else if (old != null) Details(old.plot, old.line, emptyList()) else if (asked) { blocked = true; null } else if (blocked || source?.xtream != true) null else try {
            if (i.kind == Kind.SERIES) Xtream.series(source, i.url, db) else Xtream.movie(source, i.url)
        } catch (e: IOException) { blocked = true; null } catch (e: JSONException) { null }
        val info = Info(
            a?.plot.orEmpty().ifEmpty { x?.plot.orEmpty() }, a?.line.orEmpty().ifEmpty { x?.info.orEmpty() },
            a?.people.orEmpty().ifEmpty { x?.cast.orEmpty() }, a?.poster.orEmpty(),
        )
        val empty = info.plot.isEmpty() && info.line.isEmpty() && info.people.isEmpty()
        // No answer from the server is not the same as no description, so it is not stored for a month.
        if (!empty && !blocked) {
            val people = Person.text(info.people)
            later { db.writableDatabase.execSQL("INSERT OR REPLACE INTO meta VALUES(?,?,?,?,?,?,?)", arrayOf<Any>(
                i.key, info.plot, info.line, people, info.people.joinToString(" ; ") { Search.foldTitle(Names.norm(it.name)) }, info.poster, System.currentTimeMillis())) }
        }
        return if (empty) null else info
    }
}
