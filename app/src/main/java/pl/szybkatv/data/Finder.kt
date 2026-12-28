package pl.szybkatv.data

import pl.szybkatv.core.Dictionary
import pl.szybkatv.core.Kind
import pl.szybkatv.core.People
import pl.szybkatv.core.Search
import pl.szybkatv.R
import pl.szybkatv.tr

/** A search result; [why] says why it matches when the name does not show it. */
class Hit(val id: Long, val why: String, val foreign: Boolean = false, /** Only similar: there was a typo. */ val fuzzy: Boolean = false)

/** Search over the whole database. Call off the main thread. */
class Finder(private val db: Db) {
    @Volatile private var words: Dictionary? = null
    @Volatile private var edition = -1
    /** Whether typos can be recognized already. */
    val ready get() = words != null && edition == db.edition

    /** Typo dictionary, made again only after a change of a playlist. It takes long, so exact results do not wait for it. */
    @Synchronized
    fun prepare() {
        if (ready) return
        val now = db.edition
        val list = ArrayList<String>()
        db.readableDatabase.rawQuery("SELECT term FROM terms WHERE col='*' AND length(term)>2", null).use { c -> while (c.moveToNext()) list += c.getString(0) }
        words = Dictionary(list)
        edition = now
    }

    private class Found(val id: Long, val outside: Boolean, val rating: Float, val rank: Int, val title: Int, val far: Int)

    /** Cast; slower than titles, so the screen adds it only afterwards. */
    fun more(raw: String, q: Query, person: Person? = null): List<Hit> {
        val text = Search.Text(raw)
        if (text.folded.length <= 2) return emptyList()
        val out = LinkedHashMap<Long, Hit>()
        for ((id, name) in people(text.folded, q, person)) if (id !in out) out[id] = Hit(id, tr(R.string.in_cast, name))
        return out.values.toList()
    }

    /** Adds [extra] after certain hits but before similar ones with a typo; one version of each item. */
    fun join(hits: List<Hit>, extra: List<Hit>): List<Hit> {
        val out = LinkedHashMap<Long, Hit>()
        for (h in hits.filter { !it.fuzzy } + extra + hits.filter { it.fuzzy }) if (h.id !in out) out[h.id] = h
        return db.groups().merged(out.keys.toLongArray(), first = true).map { out.getValue(it) }
    }

    /** Items whose title matches [raw]. Without [typos] only what is spelled right, which takes a fraction of the time. */
    fun find(raw: String, q: Query, limit: Int = 200, typos: Boolean = true): List<Hit> {
        val text = Search.Text(raw)
        if (text.isEmpty) return emptyList()
        val found = LinkedHashMap<Long, Found>()
        /** Returns true when everything that matches has fitted. */
        fun run(match: String, max: Int): Boolean {
            // One pass over the index for both language groups; they split only in sorting.
            if (rows(match, q, null, max, text, found) < max) return true
            if (q.regions.isNotEmpty()) {
                rows(match, q, true, max, text, found)
                if (found.size < limit) rows(match, q, false, max / 3, text, found)
            }
            return false
        }
        // The widest question first: if everything fitted, narrower ones would add nothing.
        val all = text.folded.length > 1 && run(match(text.words), FIRST)
        if (!all) {
            run("^" + text.folded, FIRST)
            run("^" + match(text.words), FIRST)
        }
        // One letter matches half of the playlist; titles starting with it are enough then.
        if (text.folded.length > 1) {
            for (j in text.joins()) run(match(j), 60)
            if (typos && found.size < ENOUGH) {
                val wide = text.words.map { w ->
                    val more = w.forms.flatMap { words?.similar(it, w.prefix).orEmpty() }
                    Search.Word((w.forms + more).distinct(), w.prefix)
                }
                if (wide.zip(text.words).any { (a, b) -> a.forms.size > b.forms.size }) run(match(wide), 200)
            }
        }
        val names = found.values.sortedWith(
            compareBy<Found>({ it.rank == Search.FUZZY }, { it.outside }, { it.rank }, { it.far }).thenByDescending { it.rating }
        )
        val out = LinkedHashMap<Long, Hit>()
        val others = db.itemsInOrder(names.filter { it.title > 0 }.take(limit).map { it.id }).associateBy { it.id }
        fun add(f: Found) {
            val other = others[f.id]?.others?.getOrNull(f.title - 1)
            out[f.id] = Hit(f.id, if (other == null) "" else tr(R.string.title_matches, other), f.outside, f.rank == Search.FUZZY)
        }
        names.filter { it.rank != Search.FUZZY }.take(limit).forEach(::add)
        names.filter { it.rank == Search.FUZZY }.forEach { if (it.id !in out) add(it) }
        return db.groups().merged(out.keys.toLongArray()).take(limit).mapNotNull { out[it] }
    }

    // In FTS4 without extensions OR binds tighter than a space, so brackets are not needed.
    private fun match(words: List<Search.Word>) =
        words.joinToString(" ") { w -> w.forms.joinToString(" OR ") { if (w.prefix) "$it*" else it } }

    private fun rows(match: String, q: Query, inside: Boolean?, max: Int, text: Search.Text, into: MutableMap<Long, Found>): Int {
        val args = arrayListOf(match)
        val where = db.filters(q, args, regions = false, few = true)
        val region = if (q.regions.isEmpty() || inside == null) "" else {
            args += q.regions
            " AND i.region ${if (inside) "" else "NOT "}IN ('','MULTI',${q.regions.joinToString(",") { "?" }})"
        }
        return db.readableDatabase.rawQuery(
            "SELECT i.id,i.rating,fts.norm,i.region FROM fts CROSS JOIN item i ON i.id=fts.docid WHERE fts.norm MATCH ? AND ${db.kinds(q, few = true)}$where$region LIMIT $max",
            args.toTypedArray()
        ).use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                if (id in into) continue
                val index = c.getString(2)
                val s = Search.score(text, index)
                val far = if (s.rank < Search.FUZZY) 0 else index.substringBefore(" ${Search.JOINED} ").split(" ${Search.TITLE} ")
                    .minOf { Search.distance(text.folded, it, 12, prefix = true) }
                into[id] = Found(id, q.regions.isNotEmpty() && c.getString(3).let { it.isNotEmpty() && it != "MULTI" && it !in q.regions }, c.getFloat(1), s.rank, s.title, far)
            }
            c.count
        }
    }

    /** Cast of items whose description has already been fetched. With a selected person [who], someone else of the same name is left out. */
    private fun people(folded: String, q: Query, who: Person?): List<Pair<Long, String>> {
        val args = arrayListOf("%$folded%")
        val where = db.filters(q, args, few = true)
        return db.readableDatabase.rawQuery(
            "SELECT i.id,m.people FROM meta m CROSS JOIN item i ON i.key=m.key WHERE m.peoplefold LIKE ? AND ${db.kinds(q, few = true)}$where LIMIT 60", args.toTypedArray()
        ).use { c ->
            val out = ArrayList<Pair<Long, String>>()
            while (c.moveToNext()) {
                val name = Person.list(c.getString(1)).firstOrNull { (who == null || who.id == 0 || it.id == 0 || it.id == who.id) && folded in Search.foldTitle(pl.szybkatv.core.Names.norm(it.name)) } ?: continue
                out += c.getLong(0) to name.name
            }
            out
        }
    }

    /** Items on the playlist with exactly the same title as [t]; the year may differ by one. */
    fun same(t: Title, q: Query): List<Long> {
        val out = LinkedHashSet<Long>()
        for (name in t.names) {
            val text = Search.Text(name)
            if (text.isEmpty) continue
            val args = arrayListOf("\"${text.folded}\"")
            val where = db.filters(q, args, few = true)
            db.readableDatabase.rawQuery(
                "SELECT i.id,i.year,fts.norm FROM fts CROSS JOIN item i ON i.id=fts.docid WHERE fts.norm MATCH ? AND ${db.kinds(q, few = true)}$where" +
                    (if (t.kind >= 0) " AND +i.kind=${t.kind}" else " AND +i.kind<>${Kind.LIVE}") + " LIMIT 50", args.toTypedArray()
            ).use { c ->
                while (c.moveToNext()) {
                    val year = c.getInt(1)
                    if (year > 0 && t.year > 0 && Math.abs(year - t.year) > 1) continue
                    if (text.folded in c.getString(2).substringBefore(" ${Search.JOINED} ").split(" ${Search.TITLE} ")) out += c.getLong(0)
                }
            }
        }
        return db.groups().merged(out.toLongArray()).toList()
    }

    companion object { private const val FIRST = 300; /** With this many certain hits similar names would be just noise. */ const val ENOUGH = 3 }
}

/** A title known from outside the playlist: names in various languages, year and type (-1 when unknown). */
class Title(val names: List<String>, val year: Int, val kind: Int)

/** A person and their filmography from one source. */
class Cast(val name: String, val tmdb: Int, val imdb: String, val titles: List<Title>) {
    val who get() = People.Who(name, tmdb, imdb, titles.map { People.Work(it.names, it.year) })
}

/** [photo] is a TMDB path: empty when there is no photo, null when nobody has asked yet (cast stored before 0.1.7 or given by the provider). */
class Person(val id: Int, val name: String, val role: String = "", val photo: String? = null) {
    val picture get() = if (photo.isNullOrEmpty()) "" else "tmdbp:$photo"
    val initials get() = name.split(' ').filter { it.isNotEmpty() }.let { w -> listOfNotNull(w.firstOrNull(), w.drop(1).lastOrNull()) }.joinToString("") { it.take(1).uppercase() }

    /** The photo is the fourth field, because versions before 0.1.7 read only the first three. */
    companion object {
        fun list(s: String): List<Person> = s.split('\n').mapNotNull {
            val p = it.split('|')
            if (p.size < 2) null else Person(p[0].toIntOrNull() ?: 0, p[1], p.getOrElse(2) { "" }, p.getOrNull(3))
        }
        fun text(l: List<Person>) = l.joinToString("\n") { "${it.id}|${it.name.replace('|', ' ')}|${it.role.replace('|', ' ').replace('\n', ' ')}${if (it.photo == null) "" else "|" + it.photo}" }
    }
}
