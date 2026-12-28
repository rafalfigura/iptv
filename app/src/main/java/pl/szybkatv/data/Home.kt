package pl.szybkatv.data

import pl.szybkatv.core.Daily
import pl.szybkatv.core.Kind
import pl.szybkatv.core.RowOrder
import pl.szybkatv.R
import pl.szybkatv.tr

/** Content of the Start screen computed locally from the database; call off the main thread. */
class Home(
    val recent: List<Item>, val favourites: List<Item>, val watch: List<Item>, val today: List<Item>,
    val added: List<Item>, /** Rows in order, without hidden ones. */ val rows: List<Entry>, val now: Map<String, Programme>,
    /** Content of the first category rows, those that fit on the first screen; the others are read when they come near it. */ val tops: Map<Long, Content> = emptyMap(),
) {
    /** What a category row shows. */
    class Content(val items: List<Item>, val now: Map<String, Programme>)

    /** Everything visible on the screen: two equal ones need no new layout. */
    val sign: List<Any> by lazy {
        fun of(i: Item): Any = listOf(i.id, i.name, i.logo, i.fav, i.watch, i.pos, i.dur, i.episode, i.added, i.newEpisodes)
        fun of(m: Map<String, Programme>): Any = m.mapValues { it.value.start to it.value.title }
        listOf(listOf(recent, favourites, watch, today, added).map { it.map(::of) }, rows.map { listOf(it.key, it.name, it.category?.id ?: -1L, it.category?.count ?: it.count) }, of(now),
            tops.map { (id, c) -> listOf(id, c.items.map(::of), of(c.now)) })
    }

    /** One row: a category or a fixed row. */
    class Entry(val key: String, val name: String, val category: Category?, val hidden: Boolean, val count: Int)

    companion object {
        const val ROW = 20
        /** How many rows the first screen holds, together with the reserve below it. */
        private const val FIRST = 6

        /** All rows in the chosen order; [hidden] adds hidden ones and skips the limit, for arranging. */
        fun entries(db: Db, settings: Settings, q: Query, hidden: Boolean = false): List<Entry> {
            val off = settings.rowsOff(q.kind)
            // The same number shown next to the name decides about the place: from two items at the very top, a single one below favourites.
            val n = if (q.kind == Kind.LIVE) 0 else db.ids(Query(q.kind, Query.WATCH, emptySet(), 0, 0, q.adult)).size
            val watch = RowOrder.WATCH to tr(R.string.watchlist)
            val fixed = listOf("recent" to tr(R.string.recently_played), "fav" to tr(R.string.favourites), "today" to tr(R.string.for_today), "added" to tr(R.string.recently_added))
                .let { l -> if (n >= 2) listOf(watch) + l else l.flatMap { if (it.first == "fav") listOf(it, watch) else listOf(it) } }
                .filter { q.kind != Kind.LIVE || it.first != "added" && it != watch }.map { Entry(it.first, it.second, null, it.first in off, if (it == watch) n else 0) }
            val mode = settings.rowMode(q.kind)
            val all = fixed + db.orderedCategories(q, mode, hidden).map { Entry(RowOrder.key(it.kind, it.raw), it.name, it, it.hidden, it.count) }
            val same = all.groupBy { it.key }
            val sorted = RowOrder.order(all.map { it.key }, if (mode == RowOrder.OWN) settings.rowOwn(q.kind) else null, settings.rowPins(q.kind)).flatMap { same.getValue(it) }
            if (hidden) return sorted
            var left = settings.rowLimit.let { if (it == 0) Int.MAX_VALUE else it }
            return sorted.filter { !it.hidden && (it.category == null || left-- > 0) }
        }

        fun query(s: Settings) = Query(s.type, Query.ALL, s.regions, s.minQuality, s.sort, s.adult)

        fun load(db: Db, guide: Guide, settings: Settings, q: Query): Home {
            val recent = db.itemsInOrder(db.ids(Query(q.kind, Query.RECENT, emptySet(), 0, 0, q.adult), ROW).toList())
            val fav = db.itemsInOrder(db.ids(Query(q.kind, Query.FAVOURITES, emptySet(), 0, 0, q.adult), ROW).toList())
            val watch = if (q.kind == Kind.LIVE) emptyList() else db.itemsInOrder(db.ids(Query(q.kind, Query.WATCH, emptySet(), 0, 0, q.adult), ROW).toList())
            val kinds = listOf(Kind.MOVIE, Kind.SERIES).filter { q.kind == Query.ANY || q.kind == it }
            val added = if (q.kind == Kind.LIVE) emptyList() else db.itemsInOrder(db.addedIds(q, 30, ROW).toList())
            val rows = entries(db, settings, q)
            val empty = setOf("recent" to recent, "fav" to fav, "watch" to watch, "added" to added).filter { it.second.isEmpty() }.map { it.first }
            val tops = rows.filter { it.key !in empty }.take(FIRST).mapNotNull { it.category }.associate { it.id to content(db, guide, q, it) }
            return Home(
                recent, fav, watch, db.itemsInOrder(kinds.mapNotNull { today(db, settings, q, it) }), added,
                rows, guide.now((recent + fav).filter { it.kind == Kind.LIVE }.map { it.key }), tops,
            )
        }

        /** The first items of a category. */
        fun content(db: Db, guide: Guide, q: Query, c: Category): Content {
            val items = db.itemsInOrder(db.ids(Query(c.kind, c.id, q.regions, q.minQuality, q.sort, q.adult), ROW).toList())
            return Content(items, if (c.kind == Kind.LIVE) guide.now(items.map { it.key }) else emptyMap())
        }

        /** Item for today: once picked it stays until midnight; [redraw] picks another. */
        fun today(db: Db, settings: Settings, q: Query, kind: Int, redraw: Boolean = false): Long? {
            // Usually it is already picked, and then nobody waits for a draw going on in the background.
            if (!redraw) picked(db, settings, q, kind)?.let { return it }
            return drawn(db, settings, q, kind, redraw)
        }

        private fun picked(db: Db, settings: Settings, q: Query, kind: Int) = settings.dailyKey(kind, Daily.today())?.let { db.idOf(it, kind, q) }

        @Synchronized
        private fun drawn(db: Db, settings: Settings, q: Query, kind: Int, redraw: Boolean): Long? {
            val day = Daily.today()
            val old = picked(db, settings, q, kind)
            if (old != null && !redraw) return old
            val new = Daily.pick(db.draw(kind, q, old), old) ?: old
            if (new != null) db.item(new)?.let { settings.setDailyKey(kind, day, it.key) }
            return new
        }
    }
}

/** Home screens of all types kept ready in memory, so that a change of the type only shows one of them. */
class Shelf {
    /** [version] of the data it was read from; [sources] as in the home screen. */
    class Ready(val home: Home, val q: Query, val sources: Int, val version: Int)

    private val all = java.util.concurrent.ConcurrentHashMap<Int, Ready>()

    /** Only one that is still true: read after the last change and with the same filters. */
    fun get(q: Query, version: Int): Ready? = all[q.kind]?.takeIf { it.version == version && it.q.regions == q.regions && it.q.minQuality == q.minQuality && it.q.sort == q.sort && it.q.adult == q.adult }
    fun put(r: Ready) { all[r.q.kind] = r }
}
