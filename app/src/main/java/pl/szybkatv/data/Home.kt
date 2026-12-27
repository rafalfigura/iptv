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
) {
    /** One row: a category or a fixed row. */
    class Entry(val key: String, val name: String, val category: Category?, val hidden: Boolean, val count: Int)

    companion object {
        const val ROW = 20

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
            return Home(
                recent, fav, watch,
                db.itemsInOrder(kinds.mapNotNull { today(db, settings, q, it) }),
                if (q.kind == Kind.LIVE) emptyList() else db.itemsInOrder(db.addedIds(q, 30, ROW).toList()),
                entries(db, settings, q), guide.now((recent + fav).filter { it.kind == Kind.LIVE }.map { it.key }),
            )
        }

        /** Counts in advance what the other types need, so that a change of the type reads only the rows on screen. */
        fun warm(db: Db, settings: Settings, q: Query) {
            for (k in listOf(Kind.LIVE, Kind.MOVIE, Kind.SERIES, Query.ANY)) {
                entries(db, settings, q.with(k))
                if (k != Kind.LIVE) db.addedIds(q.with(k), 30, ROW)
                if (k == Kind.MOVIE || k == Kind.SERIES) today(db, settings, q, k)
            }
        }

        /** Item for today: once picked it stays until midnight; [redraw] picks another. */
        @Synchronized
        fun today(db: Db, settings: Settings, q: Query, kind: Int, redraw: Boolean = false): Long? {
            val day = Daily.today()
            val old = settings.dailyKey(kind, day)?.let { db.idOf(it, kind, q) }
            if (old != null && !redraw) return old
            val new = Daily.pick(db.unwatched(kind, q), old) ?: old
            if (new != null) db.item(new)?.let { settings.setDailyKey(kind, day, it.key) }
            return new
        }
    }
}
