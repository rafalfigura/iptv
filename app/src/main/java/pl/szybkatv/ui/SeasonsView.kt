package pl.szybkatv.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import pl.szybkatv.R
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Nav
import pl.szybkatv.data.Episode
import pl.szybkatv.data.Item
import pl.szybkatv.tr

/** Seasons one below another and episodes horizontally. Left from the first episode is the last one, as in the rows on the home screen. */
@SuppressLint("ViewConstructor")
class SeasonsView(activity: Activity, private val play: (Episode) -> Unit, private val hold: (Episode) -> Unit) : RecyclerView(activity) {
    private val app = activity.app
    private val width = tile(context)
    private val tilePool = RecycledViewPool().apply { setMaxRecycledViews(0, 24) }

    private class Season(val number: Int, val episodes: List<Episode>) { var last = -1; val count = count(episodes) }
    private var seasons = emptyList<Season>()
    private var total = 0

    /** Whether the last key was held; set by the screen. */
    var held = false
    /** What is above the first season. */
    var above: () -> View? = { null }

    init {
        layoutManager = Aligned()
        adapter = Rows()
        itemAnimator = null
        clipChildren = false
        clipToPadding = false
        setPadding(0, 0, 0, context.dp(20))
        isFocusable = false
    }

    /** The selected season stands at the top, so that a part of the next one always shows below it. */
    private inner class Aligned : LinearLayoutManager(context) {
        override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect, immediate: Boolean, focusedChildVisible: Boolean): Boolean {
            val by = getDecoratedTop(child) - paddingTop
            if (by == 0 || !parent.canScrollVertically(if (by > 0) 1 else -1)) return false
            if (immediate || held) parent.scrollBy(0, by) else parent.smoothScrollBy(0, by)
            return true
        }
    }

    /** The series whose cover replaces missing episode stills. */
    var series: Item? = null

    /** The first time it selects [start], later it leaves the selection in place. */
    fun show(all: List<Episode>, start: Episode?) {
        val old = seasons.associate { it.number to it.last }
        val focused = focusedChild?.let(::getChildAdapterPosition) ?: -1
        total = total(all)
        seasons = all.groupBy { it.season }.map { (n, l) -> Season(n, l).apply { last = old[n] ?: -1 } }
        if (start != null) seasons.find { it.number == start.season }?.let { it.last = it.episodes.indexOf(start) }
        adapter!!.notifyDataSetChanged()
        val at = if (start != null) seasons.indexOfFirst { it.number == start.season } else focused
        if (at in seasons.indices) { scrollToPosition(at); post { enter(at, 0) } }
    }

    private fun enter(at: Int, x: Int): View? {
        val s = seasons.getOrNull(at) ?: return null
        val h = findViewHolderForAdapterPosition(at) as? Holder
        if (h == null) {
            scrollToPosition(at)
            post { if (findViewHolderForAdapterPosition(at) != null) enter(at, x) }
            return this
        }
        h.list.go(Nav.tile(s.last, s.episodes.size, x, width))
        return h.itemView
    }

    override fun onRequestFocusInDescendants(direction: Int, rect: Rect?): Boolean = enter(0.coerceAtLeast((layoutManager as LinearLayoutManager).findFirstCompletelyVisibleItemPosition()), 0) != null

    override fun focusSearch(focused: View, direction: Int): View? {
        if (direction != View.FOCUS_UP && direction != View.FOCUS_DOWN) return super.focusSearch(focused, direction)
        val from = findContainingItemView(focused)?.let(::getChildAdapterPosition) ?: return focused
        val to = from + if (direction == View.FOCUS_DOWN) 1 else -1
        if (to < 0) return above() ?: focused
        if (to >= seasons.size) return focused
        val at = IntArray(2); focused.getLocationInWindow(at)
        enter(to, at[0] + focused.width / 2 - context.dp(26))
        return findFocus() ?: focused
    }

    private inner class Rows : Adapter<Holder>() {
        override fun getItemCount() = seasons.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int) = Holder()
        override fun onBindViewHolder(h: Holder, position: Int) = h.bind(seasons[position])
    }

    private inner class Holder : ViewHolder(context.column()) {
        private val title: TextView = context.label(size = 14f, bold = true)
        val list = RowList(context, { false }) { held }
        private var season: Season? = null
        private val tiles = object : Adapter<ViewHolder>() {
            override fun getItemCount() = season?.episodes?.size ?: 0
            override fun onCreateViewHolder(parent: ViewGroup, type: Int): ViewHolder {
                val t = Tile(app, context, LOOK, width, icon = false).apply { layoutParams = LayoutParams(this@SeasonsView.width, MATCH) }
                t.setOnClickListener { (t.tag as? Episode)?.let(play) }
                t.setOnLongClickListener { (t.tag as? Episode)?.let(hold); true }
                return object : ViewHolder(t) {}
            }
            override fun onBindViewHolder(h: ViewHolder, position: Int) {
                val e = season!!.episodes[position]
                h.itemView.tag = e
                (h.itemView as Tile).bind(asItem(e, series, season!!.count, total), null, note(e))
            }
        }

        init {
            (itemView as ViewGroup).apply {
                layoutParams = LayoutParams(MATCH, WRAP)
                clipChildren = false
                addView(title, params(MATCH, WRAP, left = context.dp(30), top = context.dp(5), bottom = context.dp(3)))
                addView(list, params(MATCH, context.dp(LOOK.height)))
            }
            list.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
            list.clipChildren = false
            list.setRecycledViewPool(tilePool)
            list.adapter = tiles
            list.moved = { season?.last = list.last }
        }

        fun bind(s: Season) {
            season = s
            title.text = "${name(s.number)} (${s.episodes.size})"
            list.last = s.last
            tiles.notifyDataSetChanged()
            list.scrollToPosition(s.last.coerceAtLeast(0))
        }
    }

    companion object {
        private val LOOK = Look.RECENT
        /** Titles that are only a number, in the languages of the providers. */
        private val PLAIN = listOf("Odcinek", "Episode")
        /** The width of one episode. */
        fun tile(context: android.content.Context) = (context.resources.displayMetrics.widthPixels - context.dp(52)) / LOOK.columns
        fun name(season: Int) = if (season == 0) tr(R.string.specials) else tr(R.string.season_n, season)

        fun note(e: Episode) = when {
            e.pos > 0 && e.dur > e.pos -> pl.szybkatv.core.Seek.left(e.dur - e.pos, inside = true)
            e.seen -> tr(R.string.watched)
            else -> ""
        }

        /** How many different episodes the season has; [asItem] compares it with TMDB. */
        fun count(all: List<Episode>) = all.distinctBy { it.number }.size
        /** How many episodes the whole series has, if the playlist numbers them consecutively; otherwise 0. */
        fun total(all: List<Episode>) = pl.szybkatv.core.EpisodeMatch.running(all.map { it.season to it.number })

        /** An episode as an item, so that the same tile draws it; number -1 means that it has only its own picture. */
        fun asItem(e: Episode, show: Item?, count: Int, total: Int) = Item(0, 0, Kind.SERIES, if (e.title.isEmpty() || e.title in PLAIN.map { "$it ${e.number}" }) tr(R.string.episode_n, e.number) else "${e.number}. ${e.title}", "", 0, 0, 0f, e.image, e.url, "", e.key,
            "", "", false, e.pos, e.dur, 0, false, "", emptyList(), -1,
            (if (show != null && show.number > 0) listOf("tmdbs:${show.number}:${e.season}:${e.number}:$count:$total:${e.title}") else emptyList()) + show?.pictures(true).orEmpty())
    }
}
