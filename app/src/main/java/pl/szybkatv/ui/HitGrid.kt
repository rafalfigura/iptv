package pl.szybkatv.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import pl.szybkatv.core.GridNav
import pl.szybkatv.core.Kind
import pl.szybkatv.data.Item
import pl.szybkatv.data.Programme

/** Search results: the same tiles as on the home screen, in groups by type with a count in the header. */
@SuppressLint("ViewConstructor")
class HitGrid(activity: Activity, private val room: Int, private val pick: (Item) -> Unit, private val hold: (Item) -> Unit, private val selected: (Item) -> Unit) : RecyclerView(activity) {
    private val app = activity.app
    private var cells = emptyList<Cell>()
    private var nav = GridNav(emptyList())
    /** Number of the selected result, not its place: added results must not move the selection. */
    var current = -1L
        private set

    private class Cell(val title: String, val item: Item? = null, val now: Programme? = null, val note: String? = null)

    init {
        layoutManager = GridLayoutManager(context, SPAN).apply {
            spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() { override fun getSpanSize(position: Int) = span(cells[position]) }
        }
        adapter = Cells()
        itemAnimator = null // tiles that stay do not flicker while text is being typed
        clipChildren = false
        clipToPadding = false
        setPadding(0, 0, 0, context.dp(24))
        isFocusable = false
        overScrollMode = OVER_SCROLL_NEVER
    }

    private fun span(c: Cell) = when (c.item?.kind) { null -> SPAN; Kind.LIVE -> SPAN / 4; else -> SPAN / 5 }

    /** Groups in order of relevance: the first is the one the best result comes from. */
    fun show(items: List<Item>, now: Map<String, Programme>, note: (Item) -> String, keep: Boolean) {
        val had = hasFocus()
        cells = items.groupBy { it.kind }.flatMap { (kind, l) -> listOf(Cell("${NAMES[kind]} (${l.size})")) + l.map { Cell("", it, now[it.key], note(it)) } }
        nav = GridNav(cells.map { if (it.item == null) 0 else SPAN / span(it) })
        if (!keep || cells.none { it.item?.id == current }) current = cells.firstOrNull { it.item != null }?.item?.id ?: -1
        adapter!!.notifyDataSetChanged()
        if (!keep) scrollToPosition(0)
        if (had) post { if (cells.isNotEmpty()) go(place()) }
    }

    private fun place() = cells.indexOfFirst { it.item?.id == current }.let { if (it >= 0) it else nav.first() }

    /** Selects a tile, scrolling to it first if needed. */
    private fun go(n: Int) {
        val v = findViewHolderForAdapterPosition(n)?.itemView
        if (v != null) { v.requestFocus(); return }
        scrollToPosition(n)
        post { findViewHolderForAdapterPosition(n)?.itemView?.requestFocus() }
    }

    override fun onRequestFocusInDescendants(direction: Int, rect: Rect?): Boolean { if (cells.isEmpty()) return false; go(place()); return true }

    /** Left from the first column nothing happens; right from the last one and up from the first row the screen decides. */
    override fun focusSearch(focused: View, direction: Int): View? {
        val from = findContainingItemView(focused)?.let(::getChildAdapterPosition) ?: return focused
        if (from < 0) return focused
        val to = when (direction) {
            View.FOCUS_LEFT -> nav.side(from, -1); View.FOCUS_RIGHT -> nav.side(from, 1)
            View.FOCUS_UP -> nav.vertical(from, -1); View.FOCUS_DOWN -> nav.vertical(from, 1)
            else -> return super.focusSearch(focused, direction)
        }
        if (to < 0) return if (direction == View.FOCUS_UP || direction == View.FOCUS_RIGHT) parent.focusSearch(this, direction) else focused
        findViewHolderForAdapterPosition(to)?.let { return it.itemView }
        scrollBy(0, if (direction == View.FOCUS_UP) -focused.height * 2 else focused.height * 2)
        return findViewHolderForAdapterPosition(to)?.itemView ?: focused
    }

    override fun requestChildFocus(child: View, focused: View?) {
        super.requestChildFocus(child, focused)
        cells.getOrNull(getChildAdapterPosition(child))?.item?.let { current = it.id; selected(it) }
    }

    private inner class Cells : Adapter<ViewHolder>() {
        init { setHasStableIds(true) }
        override fun getItemCount() = cells.size
        override fun getItemId(position: Int) = cells[position].let { it.item?.id ?: (-2L - (cells.getOrNull(position + 1)?.item?.kind ?: 0)) }
        override fun getItemViewType(position: Int) = when (cells[position].item?.kind) { null -> 0; Kind.LIVE -> 1; else -> 2 }
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): ViewHolder {
            if (type == 0) return object : ViewHolder(context.label(size = 14f, bold = true).apply { layoutParams = LayoutParams(MATCH, WRAP); setPadding(context.dp(4), context.dp(6), 0, context.dp(3)) }) {}
            val look = if (type == 1) Look.CHANNEL else Look.POSTER
            val w = room / if (type == 1) 4 else 5
            val t = Tile(app, context, look, w).apply { layoutParams = LayoutParams(w, context.dp(look.height)) }
            val h = object : ViewHolder(t) {}
            fun item() = cells.getOrNull(h.bindingAdapterPosition)?.item
            t.setOnClickListener { item()?.let(pick) }
            t.setOnLongClickListener { item()?.let(hold); true }
            return h
        }
        override fun onBindViewHolder(h: ViewHolder, position: Int) {
            val c = cells[position]
            (h.itemView as? Tile)?.bind(c.item, c.now, c.note) ?: run { (h.itemView as TextView).text = c.title }
        }
    }

    private companion object { const val SPAN = 20; val NAMES = arrayOf("Kanały", "Filmy", "Seriale") }
}
