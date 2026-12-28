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
import pl.szybkatv.tr

private const val WIDTH = 320
private const val SLIDE = 180L

/**
 * A panel sliding in from the left over the home screen: the same types as in the top bar and below them only the names of the rows.
 * Focus does not leave it until it closes. [go] gets the id of the chosen row and moves the focus there; [closed] takes the focus back otherwise.
 */
@SuppressLint("ViewConstructor")
class SideMenu(private val activity: Activity, hint: TextView, choose: (Int) -> Unit, private val go: (String) -> Unit, private val closed: () -> Unit) : FrameLayout(activity) {
    private var type = activity.app.settings.type
    private var rows = emptyList<Row>()
    private val names = NameList()
    val types: TypeSwitch = TypeSwitch(activity, hint, again = "") { k -> if (k != activity.app.settings.type) choose(k) else toRows() }
    private val empty = activity.label(tr(R.string.categories_none), 14f, DIM, lines = 0)
    private val list: StableList = StableList(activity).apply {
        adapter = names
        clipToPadding = false
        setPadding(0, 0, 0, activity.dp(16))
        setOnItemClickListener { _, _, n, _ -> rows.getOrNull(n)?.let { hide(); go(it.id) } }
    }
    /** OK on the type that is already selected has nothing to change, so it goes down to the rows. */
    private fun toRows() { if (rows.isNotEmpty()) list.requestFocus() }
    private val shade = View(activity).apply { setBackgroundColor(0xA6000000.toInt()); setOnClickListener { close() }; isFocusable = false }
    private val panel = activity.column().apply {
        setBackgroundColor(PANEL)
        setPadding(activity.dp(16), activity.dp(17), activity.dp(16), 0)
        isClickable = true; isFocusable = false
        addView(types, params(WRAP, activity.dp(40), left = activity.dp(6)))
        addView(activity.label(tr(R.string.menu_categories), 13f, DIM, bold = true), params(WRAP, WRAP, left = activity.dp(14), top = activity.dp(18), bottom = activity.dp(6)))
        addView(empty, params(MATCH, WRAP, left = activity.dp(14), top = activity.dp(6)))
        addView(list, params(MATCH, 0, 1f))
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
        val at = if (kind == type) rows.getOrNull(list.selectedItemPosition)?.id else null
        type = kind
        rows = all
        types.select(kind)
        names.notifyDataSetChanged()
        list.visible(rows.isNotEmpty()); empty.visible(rows.isEmpty())
        list.setSelection(rows.indexOfFirst { it.id == at }.coerceAtLeast(0))
        if (isOpen && !panel.hasFocus()) types.selected.requestFocus()
    }

    /** Opens with the selection on the row [id], the one at the top of the screen. */
    fun open(id: String?) {
        if (isOpen) return
        isOpen = true
        visibility = VISIBLE
        shade.animate().cancel(); panel.animate().cancel()
        shade.alpha = 0f; panel.translationX = -activity.dp(WIDTH).toFloat()
        shade.animate().alpha(1f).setDuration(SLIDE)
        panel.animate().translationX(0f).setDuration(SLIDE)
        if (rows.isEmpty()) { types.selected.requestFocus(); return }
        list.setSelectionFromTop(rows.indexOfFirst { it.id == id }.coerceAtLeast(0), list.height / 3)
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
        View.FOCUS_DOWN -> if (focused !== list && rows.isNotEmpty()) list else focused
        else -> if (focused === list) focused else FocusFinder.getInstance().findNextFocus(types, focused, direction) ?: focused
    }

    private inner class NameList : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, old: View?, parent: ViewGroup): View =
            (old as? TextView ?: activity.label(size = 16f).apply { setPadding(activity.dp(14), activity.dp(9), activity.dp(14), activity.dp(9)) }).apply { text = rows[position].name }
    }
}
