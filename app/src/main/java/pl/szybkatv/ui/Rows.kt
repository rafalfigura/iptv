package pl.szybkatv.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.os.Parcelable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import pl.szybkatv.App
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Nav
import pl.szybkatv.data.Category
import pl.szybkatv.data.Home
import pl.szybkatv.data.Item
import pl.szybkatv.data.Programme
import pl.szybkatv.data.Query
import pl.szybkatv.R
import pl.szybkatv.tr

/** One row of the Start screen. Category rows know only the number of items at first and load their content when they show up. */
class Row(val id: String, val title: String, val look: Look?, val category: Category? = null, var items: List<Item>? = null, val notes: List<String>? = null, /** Key for pinning and arranging. */ val key: String = "", /** The title without the number of items. */ val name: String = title) {
    var now: Map<String, Programme> = emptyMap()
    var asked = false
    var pinned = false
    /** The last selected tile and the scroll offset, so that the row remembers its place. */
    var focus = -1
    var scroll: Parcelable? = null
    /** The last tile in the row. */
    val extra get() = if (id == TODAY) tr(R.string.play_random) else tr(R.string.show_all) + (category?.let { " (${it.count})" } ?: "")
    /** The "TV guide" tile at the start of the first channel row, when the TV type is selected. */
    var lead = 0
    val shown get() = items?.size ?: minOf(category?.count ?: 0, Home.ROW)

    companion object { const val TODAY = "today" }
}

class RowActions(
    val open: (Item, Row) -> Unit, val hold: (Item, Row) -> Unit, val random: () -> Unit,
    val holdRow: (Row) -> Unit, val all: (Row) -> Unit, val categories: () -> Unit, val guide: () -> Unit,
)

/** A vertical list of rows. */
@SuppressLint("ViewConstructor")
class RowsView(private val activity: Activity, private val actions: RowActions) : RecyclerView(activity) {
    private val app: App = activity.app
    private var rows = emptyList<Row>()
    private var query: Query? = null
    private var version = 0
    private val pool = RecycledViewPool().apply { for (l in Look.entries) { setMaxRecycledViews(l.ordinal * 2, 40); setMaxRecycledViews(l.ordinal * 2 + 1, 10) } }
    private val rowsAdapter = RowsAdapter()
    /** Tile width including the frame; the row sticks out 4 dp beyond the margin, so that covers line up with the title. */
    private fun width(look: Look) = (resources.displayMetrics.widthPixels - context.dp(52)) / look.columns

    init {
        layoutManager = Vertical(activity) { lean }
        // Whole rows wait for a change of the type back; making their tiles anew is the slowest part of it.
        for (l in Look.entries) recycledViewPool.setMaxRecycledViews(l.ordinal, 12)
        adapter = rowsAdapter
        itemAnimator = null
        setHasFixedSize(true)
        clipChildren = false // an enlarged tile sticks out of the row
        clipToPadding = false
        setPadding(0, 0, 0, context.dp(24))
        isFocusable = false
    }

    /** [same] means that the playlists have not changed, so categories already loaded stay without flicker. */
    fun show(list: List<Row>, q: Query, keep: Boolean, same: Boolean = false) {
        version++
        query = q
        if (keep) {
            val old = rows.associateBy { it.id }
            for (r in list) old[r.id]?.let { o -> r.focus = o.focus; r.scroll = o.scroll; if (same && r.category != null && r.items == null) { r.items = o.items; r.now = o.now; r.asked = o.items != null } }
        }
        if (!keep) lean = true
        rebuild(keep) { rows = list; rowsAdapter.notifyDataSetChanged() }
        if (!keep) { scrollToPosition(0); post { post { if (lean) { lean = false; requestLayout() } } } }
    }

    /** Another type has just been chosen: the first frame lays out only the rows on screen, and the reserve comes right after it. */
    private var lean = false

    /** Pictures of the first tiles of a home screen that is not shown yet. */
    fun preload(list: List<Row>) = app.images.preload(list.filter { it.look != null }.take(4).flatMap { r ->
        val look = r.look!!
        val tile = samples.getOrPut(look) { Tile(app, context, look, width(look)) }
        r.items.orEmpty().take(look.columns).map(tile::art)
    })
    private val samples = HashMap<Look, Tile>()

    /** Other rows are about to come, so those still waiting in the queue are not read any more. */
    fun drop() { version++ }

    val isTop get() = !canScrollVertically(-1)
    /** Back deep inside a row returns to its start. */
    fun rowToStart(): Boolean {
        val list = focusedChild?.let { (getChildViewHolder(it) as? Holder)?.list } ?: return false
        if (list.last <= 0) return false
        list.go(0)
        return true
    }

    /** During a rebuild focus flies through random tiles, so rows do not remember it then. */
    private var rebuilding = 0

    private fun rebuild(keep: Boolean, change: () -> Unit) {
        val holder = focusedChild?.let { getChildViewHolder(it) as? Holder }
        val id = holder?.row?.id
        val place = holder?.list?.last ?: 0
        val end = holder == null && focusedChild != null
        val before = rows.indexOfFirst { it.id == id }
        rebuilding++
        change()
        post {
            rebuilding--
            if (rebuilding > 0 || id == null && !end) return@post
            val at = rows.indexOfFirst { it.id == id }
            val list = (findViewHolderForAdapterPosition(at) as? Holder)?.list
            // When the selected row has disappeared (its last item removed), the selection stays in the same place on screen.
            if (keep && at < 0 && before in rows.indices && rows[before].look != null) { enter(before, 0); return@post }
            if (!keep || at < 0) { focusFirst(); return@post }
            // A pinned row changes place and the selection follows it.
            if (list == null) { rows[at].focus = place; enter(at, 0); return@post }
            list.go(place.coerceIn(0, (list.adapter?.itemCount ?: 1) - 1))
        }
    }

    /** The first row that is wholly on screen. */
    val topRow get() = rows.getOrNull((layoutManager as LinearLayoutManager).findFirstCompletelyVisibleItemPosition())?.id

    /** Puts the row right below the top bar, or as high as the end of the list allows, and selects its last tile. */
    fun jump(id: String) {
        val at = rows.indexOfFirst { it.id == id }
        if (at < 0) { focusFirst(); return }
        val r = rows[at]
        stopScroll()
        addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r0: Int, b: Int, l0: Int, t0: Int, r1: Int, b0: Int) {
                removeOnLayoutChangeListener(this)
                // The rows may have been read again in the meantime.
                post { rows.indexOfFirst { it.id == r.id }.let { if (it >= 0) enter(it, 0) else focusFirst() } }
            }
        })
        (layoutManager as LinearLayoutManager).scrollToPositionWithOffset(at, 0)
    }

    fun toTop() { scrollToPosition(0); post { focusFirst() } }

    fun focusFirst(): Boolean = enter(Nav.row(tiles(), -1, 1), 0) != null

    /**
     * Target for the down arrow from the top bar. It only answers and does not move focus: a text field itself asks the system
     * what is below it as soon as it gets focus, and a side effect would take it away at once.
     */
    fun enterFirst(): View? = if (Nav.row(tiles(), -1, 1) >= 0) this else null

    /** A down arrow right after a type change meets rows that are still being laid out: focus goes down right after the layout, unless someone has moved it in the meantime. */
    override fun onRequestFocusInDescendants(direction: Int, rect: Rect?): Boolean {
        if (!isLayoutRequested) return focusFirst()
        val from = rootView.findFocus()
        addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, l0: Int, t0: Int, r0: Int, b0: Int) {
                removeOnLayoutChangeListener(this)
                post { if (rootView.findFocus() === from) focusFirst() }
            }
        })
        return true
    }

    /** The selected row and tile. */
    class Mark(val row: String, val tile: Int)

    fun mark(): Mark? = focusedChild?.let { c ->
        rows.getOrNull(getChildAdapterPosition(c))?.let { Mark(it.id, (getChildViewHolder(c) as? Holder)?.list?.last ?: 0) }
    }

    private fun tiles() = rows.map { if (it.look == null) 1 else it.shown + it.lead + 1 }

    /** Enters the row [at]; [x] is the horizontal place we came from. Null when there is no such row. */
    private fun enter(at: Int, x: Int): View? {
        val r = rows.getOrNull(at) ?: return null
        val v = layoutManager?.findViewByPosition(at)
        if (v == null) {
            // The row is not laid out yet (a held arrow key): first scrolling, then focus.
            scrollToPosition(at)
            post { if (rows.getOrNull(at) === r && layoutManager?.findViewByPosition(at) != null) enter(at, x) }
            return this
        }
        val h = getChildViewHolder(v) as? Holder ?: return (v as ViewGroup).getChildAt(0).also { it.requestFocus() }
        h.list.go(Nav.tile(h.list.last, h.tiles.itemCount, x, width(h.look)))
        return v
    }

    /** Up and down always go to the neighbouring row; searching by geometry alone skipped shorter rows. */
    override fun focusSearch(focused: View, direction: Int): View? {
        if (direction != View.FOCUS_UP && direction != View.FOCUS_DOWN) return super.focusSearch(focused, direction)
        val v = findContainingItemView(focused) ?: return super.focusSearch(focused, direction)
        val from = getChildAdapterPosition(v)
        if (from < 0) return focused
        val to = Nav.row(tiles(), from, if (direction == View.FOCUS_DOWN) 1 else -1)
        if (to < 0) return if (direction == View.FOCUS_DOWN) focused else above() ?: focused
        val at = IntArray(2); focused.getLocationInWindow(at)
        enter(to, at[0] + focused.width / 2 - context.dp(26))
        return findFocus() ?: focused
    }

    /** Whether the last key was held; set by the screen, because focus search does not know it by itself. */
    var held = false

    /** What is above the first row. */
    var above: () -> View? = { null }

    /** Every minute: progress bars of programmes and the change to the next one. */
    fun tick() {
        for (r in holders.mapNotNull { it.row }.distinct()) if (r in rows && r.items?.any { it.kind == Kind.LIVE } == true) guide(r)
    }

    private fun guide(r: Row) {
        val keys = r.items?.filter { it.kind == Kind.LIVE }?.map { it.key }.orEmpty()
        val v = version
        app.read { val now = app.guide.now(keys); app.ui { if (v == version) { r.now = now; refresh(r) } } }
    }

    /** All rows, also those prepared in reserve off screen: they enter without being bound again, so they must get their content too. */
    private val holders = ArrayList<Holder>()

    private fun refresh(r: Row) {
        for (h in holders) if (h.row === r) {
            // A row prepared in reserve already has empty tiles, and before the first layout a list loses changes of single items.
            if (h.list.hasPendingAdapterUpdates()) h.tiles.notifyDataSetChanged() else h.tiles.changed()
        }
    }

    private fun load(r: Row) {
        val c = r.category ?: return
        val q = query ?: return
        if (r.items != null || r.asked) return
        r.asked = true
        val v = version
        app.read {
            if (v != version) return@read
            val got = Home.content(app.db, app.guide, q, c)
            app.ui { if (v == version) { val before = r.shown; r.items = got.items; r.now = got.now
                if (before == got.items.size) refresh(r) else if (holders.any { it.row === r }) rebuild(true) { rowsAdapter.notifyItemChanged(rows.indexOf(r)) } } }
        }
    }

    /** The next rows get their content before they come on screen. */
    private fun loadAfter(position: Int) { for (n in position + 1..minOf(position + 2, rows.lastIndex)) load(rows[n]) }

    /** After adding to favourites it is enough to replace one item. */
    fun replace(item: Item) { for (r in rows) r.items = r.items?.map { if (it.id == item.id) item else it }?.also { l -> if (item in l) post { refresh(r) } } }

    private class Vertical(context: Context, private val lean: () -> Boolean) : LinearLayoutManager(context) {
        /** A whole row with its title and a piece of the next one are always visible. */
        override fun requestChildRectangleOnScreen(parent: RecyclerView, child: View, rect: Rect, immediate: Boolean, focusedChildVisible: Boolean): Boolean {
            val d = child.resources.displayMetrics.density
            rect.set(0, 0, child.width, child.height + (28 * d).toInt())
            return super.requestChildRectangleOnScreen(parent, child, rect, immediate, focusedChildVisible)
        }
        override fun calculateExtraLayoutSpace(state: State, extra: IntArray) { if (lean()) { extra[0] = 0; extra[1] = 0 } else { extra[0] = height / 3; extra[1] = height / 2 } }
    }

    private inner class RowsAdapter : Adapter<ViewHolder>() {
        init { setHasStableIds(true) }
        override fun getItemCount() = rows.size
        override fun getItemId(position: Int) = rows[position].id.hashCode().toLong()
        override fun getItemViewType(position: Int) = rows[position].look?.ordinal ?: -1
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): ViewHolder =
            if (type < 0) object : ViewHolder(context.row(context.button(tr(R.string.all_categories)) { actions.categories() }, context.button(tr(R.string.tv_guide)) { actions.guide() }).apply {
                layoutParams = LayoutParams(MATCH, WRAP); setPadding(context.dp(30), context.dp(10), 0, 0)
                (getChildAt(1).layoutParams as android.widget.LinearLayout.LayoutParams).leftMargin = context.dp(8)
            }) {} else Holder(Look.entries[type])
        override fun onBindViewHolder(h: ViewHolder, position: Int) { (h as? Holder)?.bind(rows[position]); if (!lean) loadAfter(position) }
        override fun onViewRecycled(h: ViewHolder) { (h as? Holder)?.save() }
        override fun onViewDetachedFromWindow(h: ViewHolder) { (h as? Holder)?.save() }
    }

    private inner class Holder(val look: Look) : ViewHolder(context.column()) {
        private val title: TextView = context.label(size = 14f, bold = true)
        val list = RowList(context, { rebuilding > 0 }) { held }
        val tiles = Tiles(look)
        var row: Row? = null

        init {
            holders += this
            (itemView as ViewGroup).apply {
                layoutParams = LayoutParams(MATCH, WRAP)
                clipChildren = false
                addView(title, params(WRAP, WRAP, left = context.dp(30), top = context.dp(5), bottom = context.dp(3)))
                addView(list, params(MATCH, context.dp(look.height)))
            }
            list.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false).apply { initialPrefetchItemCount = look.columns }
            list.clipChildren = false
            list.setRecycledViewPool(pool)
            list.adapter = tiles
            list.moved = ::ahead
        }

        /** Four tiles that will enter next when moving in the same direction. */
        private fun ahead(step: Int) = list.post {
            val r = row ?: return@post
            val tile = (0 until list.childCount).firstNotNullOfOrNull { list.getChildAt(it) as? Tile } ?: return@post
            val edge = list.getChildAdapterPosition(list.getChildAt(if (step > 0) list.childCount - 1 else 0))
            app.images.ahead((1..4).mapNotNull { r.items?.getOrNull(edge + it * step - r.lead) }.map(tile::art))
            app.images.wake()
        }.let {}

        fun bind(r: Row) {
            if (row !== r) save()
            row = r
            title.text = r.title
            title.pin(r.pinned)
            list.last = r.focus
            tiles.show(r)
            val s = r.scroll
            if (s != null) list.layoutManager?.onRestoreInstanceState(s) else list.scrollToPosition(0)
            load(r)
        }

        fun save() { row?.let { it.focus = list.last; it.scroll = list.layoutManager?.onSaveInstanceState() } }
    }

    private inner class Tiles(private val look: Look) : Adapter<ViewHolder>() {
        private var row: Row? = null
        init { setHasStableIds(true) }

        fun show(r: Row) { row = r; notifyDataSetChanged() }
        fun changed() = notifyItemRangeChanged(0, itemCount, this)

        override fun getItemCount() = row?.let { it.shown + it.lead + 1 } ?: 0
        // The number of the place, not of the item: after the content loads, focus stays where it was.
        override fun getItemId(position: Int) = position.toLong()
        override fun getItemViewType(position: Int) = row.let { look.ordinal * 2 + if (it != null && position - it.lead in 0 until it.shown) 0 else 1 }

        override fun onCreateViewHolder(parent: ViewGroup, type: Int): ViewHolder {
            val w = width(look)
            if (type % 2 == 0) {
                val t = Tile(app, context, look, w).apply { layoutParams = LayoutParams(w, MATCH) }
                val h = object : ViewHolder(t) {}
                t.setOnClickListener { at(h)?.let { (i, r) -> actions.open(i, r) } }
                t.setOnLongClickListener { at(h)?.let { (i, r) -> actions.hold(i, r) }; true }
                return h
            }
            val t = context.label(size = 13f, bold = true, lines = 2).apply {
                layoutParams = LayoutParams(w, if (look == Look.POSTER) context.dp(161) else MATCH)
                gravity = Gravity.CENTER
                background = context.tileBox(PANEL)
                setPadding(context.dp(8), 0, context.dp(8), 0)
                isFocusable = true
                setOnFocusChangeListener { v, on -> Tile.grow(v, on) }
                setOnClickListener { view -> (view.tag as? Row)?.let { r -> if (view.getTag(R.id.lead) == true) actions.guide() else if (r.id == Row.TODAY) actions.random() else actions.all(r) } }
                setOnLongClickListener { view -> (view.tag as? Row)?.let { r -> actions.holdRow(r) }; true }
            }
            return object : ViewHolder(t) {}
        }

        private fun at(h: ViewHolder): Pair<Item, Row>? {
            // Tiles circulate between rows, so the row is taken from the last binding and not from where the tile was created.
            val r = h.itemView.tag as? Row ?: return null
            return r.items?.getOrNull(h.bindingAdapterPosition - r.lead)?.let { it to r }
        }

        override fun onBindViewHolder(h: ViewHolder, position: Int) {
            val r = row ?: return
            val t = h.itemView
            t.tag = r
            val n = position - r.lead
            if (t is Tile) { val i = r.items?.getOrNull(n); t.bind(i, i?.let { r.now[it.key] }, r.notes?.getOrNull(n)) }
            else { t.setTag(R.id.lead, n < 0); (t as TextView).text = if (n < 0) tr(R.string.tv_guide) else r.extra }
        }
        override fun onBindViewHolder(h: ViewHolder, position: Int, payloads: MutableList<Any>) = onBindViewHolder(h, position)
    }
}

/** A horizontal row: entering from above or below lands on the tile selected last. */
open class RowList(context: Context, private val frozen: () -> Boolean, private val held: () -> Boolean = { false }) : RecyclerView(context) {
    /** The selection moved right (1) or left (-1). */
    var moved: (Int) -> Unit = {}

    /** The last selected tile; -1 until someone has been here. */
    var last = -1

    /** Selects tile [n], loading it first if needed. */
    fun go(n: Int) {
        last = n
        val v = findViewHolderForAdapterPosition(n)?.itemView
        if (v != null) { v.requestFocus(); return }
        // The selected tile is about to disappear. Without this, focus would escape for a moment to the bar at the top, so the row itself holds it.
        if (hasFocus()) {
            isFocusable = true
            descendantFocusability = FOCUS_BEFORE_DESCENDANTS
            requestFocus()
        }
        addOnLayoutChangeListener(object : View.OnLayoutChangeListener {
            override fun onLayoutChange(v: View, l: Int, t: Int, r: Int, b: Int, l0: Int, t0: Int, r0: Int, b0: Int) {
                removeOnLayoutChangeListener(this)
                post {
                    val mine = isFocused
                    descendantFocusability = FOCUS_AFTER_DESCENDANTS
                    if (last == n || mine) (findViewHolderForAdapterPosition(n)?.itemView ?: getChildAt(0))?.requestFocus()
                    isFocusable = false
                }
            }
        })
        scrollToPosition(n)
    }

    init {
        itemAnimator = null
        clipToPadding = false
        setPadding(context.dp(26), 0, context.dp(26), 0)
        isFocusable = false
        overScrollMode = OVER_SCROLL_NEVER
    }

    private fun target(): View? = findViewHolderForAdapterPosition(last)?.itemView ?: getChildAt(0)

    override fun requestChildFocus(child: View, focused: View?) {
        super.requestChildFocus(child, focused)
        if (!frozen()) getChildAdapterPosition(child).let { if (it >= 0) { val step = if (it >= last) 1 else -1; last = it; moved(step) } }
    }

    override fun addFocusables(views: ArrayList<View>, direction: Int, mode: Int) {
        if (hasFocus()) super.addFocusables(views, direction, mode) else target()?.let(views::add)
    }

    override fun onRequestFocusInDescendants(direction: Int, rect: Rect?) = target()?.requestFocus() ?: false

    /**
     * At the end of a row focus does not jump to the neighbouring row; [RowsView] decides about up and down.
     * A separate press at the edge goes to the other end, so left from the first tile is directly
     * "Show all". A held arrow key stops at the edge.
     */
    override fun focusSearch(focused: View, direction: Int): View? {
        if (direction == View.FOCUS_UP || direction == View.FOCUS_DOWN) return parent.focusSearch(focused, direction)
        if (direction != View.FOCUS_LEFT && direction != View.FOCUS_RIGHT) return super.focusSearch(focused, direction)
        val step = if (direction == View.FOCUS_RIGHT) 1 else -1
        val from = findContainingItemView(focused)?.let(::getChildAdapterPosition) ?: return focused
        val to = from + step
        val count = adapter?.itemCount ?: 0
        if (from < 0) return focused
        if (to < 0 || to >= count) {
            if (count > 1 && !held()) go(if (to < 0) count - 1 else 0)
            return focused
        }
        // With fast presses the animation cannot keep up and the neighbour does not exist yet: scrolling without animation lays it out at once.
        if (findViewHolderForAdapterPosition(to) == null) { stopScroll(); scrollBy(step * focused.width * 2, 0) }
        return findViewHolderForAdapterPosition(to)?.itemView ?: focused
    }
}
