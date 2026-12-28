package pl.szybkatv.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.view.FocusFinder
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.TextView
import pl.szybkatv.R
import pl.szybkatv.core.Kind
import pl.szybkatv.data.Query
import pl.szybkatv.tr

private const val WIDTH = 320
private const val SLIDE = 180L

/**
 * A panel sliding in from the left over the home screen: the same types as in the top bar and below them only the names of the rows,
 * first the fixed ones and then the categories, which with all types at once are divided into TV, films and series.
 * Focus does not leave it until it closes. [go] gets the id of the chosen row and moves the focus there; [closed] takes the focus back otherwise.
 */
@SuppressLint("ViewConstructor")
class SideMenu(private val activity: Activity, hint: TextView, choose: (Int) -> Unit, private val go: (String) -> Unit, private val closed: () -> Unit) : FrameLayout(activity) {
    private var type = activity.app.settings.type
    /** A [Row], or the text of a heading, which cannot be selected. */
    private var lines = emptyList<Any>()
    private val names = NameList()
    val types: TypeSwitch = TypeSwitch(activity, hint, again = "") { k -> if (k != activity.app.settings.type) choose(k) else toRows() }
    private val empty = activity.label(tr(R.string.categories_none), 14f, DIM, lines = 0)
    private val list: StableList = StableList(activity).apply {
        adapter = names
        clipToPadding = false
        setPadding(0, 0, 0, activity.dp(16))
        // The neighbour of the selected row, often a heading, stays in sight.
        isVerticalFadingEdgeEnabled = true; setFadingEdgeLength(activity.dp(36))
        setOnItemClickListener { _, _, n, _ -> (lines.getOrNull(n) as? Row)?.let { hide(); go(it.id) } }
    }
    /** OK on the type that is already selected has nothing to change, so it goes down to the rows. */
    private fun toRows() { if (lines.isNotEmpty()) list.requestFocus() }
    private val shade = View(activity).apply { setBackgroundColor(0xA6000000.toInt()); setOnClickListener { close() }; isFocusable = false }
    private val panel = activity.column().apply {
        setBackgroundColor(PANEL)
        setPadding(activity.dp(16), activity.dp(17), activity.dp(16), 0)
        isClickable = true; isFocusable = false
        addView(types, params(WRAP, activity.dp(40), left = activity.dp(6)))
        addView(empty, params(MATCH, WRAP, left = activity.dp(14), top = activity.dp(24)))
        addView(list, params(MATCH, 0, 1f, top = activity.dp(20)))
    }

    var isOpen = false
        private set

    init {
        addView(shade, LayoutParams(MATCH, MATCH))
        addView(panel, LayoutParams(activity.dp(WIDTH), MATCH))
        types.select(type)
        types.setBackgroundColor(0) // the panel already has this colour
        // Invisible and not gone, so that it is laid out before the first opening.
        visibility = INVISIBLE
    }

    /** What the home screen shows now; the selection stays on the same row when it is still there. */
    fun show(all: List<Row>, kind: Int) {
        val at = if (kind == type) (lines.getOrNull(list.selectedItemPosition) as? Row)?.id else null
        type = kind
        lines = grouped(all, kind)
        types.select(kind)
        names.notifyDataSetChanged()
        list.visible(lines.isNotEmpty()); empty.visible(lines.isEmpty())
        list.setSelection(place(at))
        if (isOpen && !panel.hasFocus()) types.selected.requestFocus()
    }

    private fun grouped(all: List<Row>, kind: Int): List<Any> {
        val (categories, fixed) = all.partition { it.category != null }
        if (categories.isEmpty()) return fixed
        if (kind != Query.ANY) return fixed + tr(R.string.menu_categories) + categories
        return fixed + listOf(Kind.LIVE to R.string.categories_tv, Kind.MOVIE to R.string.categories_movies, Kind.SERIES to R.string.categories_series)
            .flatMap { (k, name) -> categories.filter { it.category?.kind == k }.let { if (it.isEmpty()) it else listOf(tr(name)) + it } }
    }

    /** Where the row [id] is, otherwise the first one that can be selected. */
    private fun place(id: String?) = lines.indexOfFirst { it is Row && it.id == id }.let { n -> if (n >= 0) n else lines.indexOfFirst { it is Row }.coerceAtLeast(0) }

    /** Opens with the selection on the row [id], the one at the top of the screen. */
    fun open(id: String?) {
        if (isOpen) return
        isOpen = true
        visibility = VISIBLE
        shade.animate().cancel(); panel.animate().cancel()
        shade.alpha = 0f; panel.translationX = -activity.dp(WIDTH).toFloat()
        shade.animate().alpha(1f).setDuration(SLIDE)
        panel.animate().translationX(0f).setDuration(SLIDE)
        if (lines.isEmpty()) { types.selected.requestFocus(); return }
        list.setSelectionFromTop(place(id), list.height / 3)
        list.requestFocus()
    }

    fun close() { if (isOpen) { hide(); closed() } }

    private fun hide() {
        isOpen = false
        shade.animate().alpha(0f).setDuration(SLIDE)
        panel.animate().translationX(-activity.dp(WIDTH).toFloat()).setDuration(SLIDE).withEndAction {
            // The chosen row may have disappeared in the meantime.
            if (hasFocus()) closed()
            visibility = INVISIBLE
        }
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        // The panel is sliding out and the chosen row takes the focus in a moment.
        if (!isOpen) return e.keyCode != KeyEvent.KEYCODE_BACK
        if (e.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT && list.isFocused) { if (e.action == KeyEvent.ACTION_DOWN) close(); return true }
        return super.dispatchKeyEvent(e)
    }

    override fun focusSearch(focused: View, direction: Int): View? = when (direction) {
        View.FOCUS_UP -> if (focused === list) types.selected else focused
        View.FOCUS_DOWN -> if (focused !== list && lines.isNotEmpty()) list else focused
        else -> if (focused === list) focused else FocusFinder.getInstance().findNextFocus(types, focused, direction) ?: focused
    }

    private inner class NameList : BaseAdapter() {
        override fun getCount() = lines.size
        override fun getItem(position: Int) = lines[position]
        override fun areAllItemsEnabled() = false
        override fun isEnabled(position: Int) = lines.getOrNull(position) is Row
        override fun getViewTypeCount() = 2
        override fun getItemViewType(position: Int) = if (lines[position] is Row) 0 else 1
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, old: View?, parent: ViewGroup): View {
            val line = lines[position]
            val v = old as? TextView ?: if (line is Row) activity.label(size = 16f).apply { setPadding(activity.dp(14), activity.dp(9), activity.dp(14), activity.dp(9)) }
                else activity.label(size = 13f, color = DIM, bold = true).apply { setPadding(activity.dp(14), activity.dp(16), activity.dp(14), activity.dp(6)) }
            return v.apply { text = (line as? Row)?.name ?: "$line" }
        }
    }
}
