package pl.szybkatv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import pl.szybkatv.core.Kind
import pl.szybkatv.core.RowOrder
import pl.szybkatv.data.Home
import pl.szybkatv.data.Query
import pl.szybkatv.data.RowEdit
import pl.szybkatv.R
import pl.szybkatv.tr

/** Arranging the home screen rows, separately for each type. Changes are saved on exit. */
class OrderActivity : Activity() {
    private var type = Query.ANY
    private var rows = ArrayList<Home.Entry>()
    private var pins = emptySet<String>()
    private var lifted = false
    private var moved = false
    private var movedWatch = false
    private var wanted: String? = null
    private lateinit var tabs: List<Button>
    private lateinit var order: Button
    private lateinit var hint: TextView
    private lateinit var list: StableList

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        type = intent.getIntExtra("type", app.settings.type)
        wanted = intent.getStringExtra("key")
        tabs = TYPES.map { (k, name) -> button(name) { if (k != type) { save(); type = k; load() } } }
        order = button("") {
            Dialogs.pick(this, tr(R.string.rows_order_type, name(type)), MODES, app.settings.rowMode(type)) { save(); app.settings.setRowMode(type, it); app.changed(); load() }
        }
        hint = label("", 13f, DIM)
        list = StableList(this).apply {
            adapter = Adapter
            setOnItemClickListener { _, _, pos, _ -> if (pos == rows.size) reset() else { lifted = !lifted; refresh() } }
            setOnItemLongClickListener { _, _, _, _ -> true }
        }
        setContentView(column().apply {
            setBackgroundColor(BG)
            setPadding(dp(30), dp(18), dp(30), dp(12))
            addView(row().apply {
                tabs.forEach { addView(it, params(WRAP, WRAP, right = dp(6))) }
                addView(View(context), params(0, 1, 1f))
                addView(order)
            })
            addView(hint, params(MATCH, WRAP, top = dp(8), bottom = dp(6), left = dp(4)))
            addView(list, params(MATCH, 0, 1f))
        })
        refresh()
        load(first = true)
    }

    private fun load(first: Boolean = false) {
        lifted = false
        tabs.forEachIndexed { n, v -> v.isActivated = TYPES[n].first == type }
        order.text = tr(R.string.order_one, MODES[app.settings.rowMode(type)].lowercase())
        val t = type
        app.read {
            val found = RowEdit.list(app, t)
            app.ui {
                if (t != type || isDestroyed) return@ui
                rows = ArrayList(found)
                pins = app.settings.rowPins(t).toSet()
                refresh()
                if (first) list.post { list.requestFocus(); list.setSelection(rows.indexOfFirst { it.key == wanted }.coerceAtLeast(0)) }
            }
        }
    }

    private fun refresh() {
        hint.text = if (lifted) tr(R.string.order_lifted)
        else tr(R.string.order_hint)
        hint.setTextColor(if (lifted) ACCENT else DIM)
        Adapter.notifyDataSetChanged()
    }

    override fun dispatchKeyEvent(e: KeyEvent): Boolean {
        val at = list.selectedItemPosition
        if (!list.hasFocus() || at !in rows.indices) return super.dispatchKeyEvent(e)
        val down = e.action == KeyEvent.ACTION_DOWN
        when (e.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (!lifted) return super.dispatchKeyEvent(e)
                if (down) move(at, at + RowOrder.step(e.repeatCount) * if (e.keyCode == KeyEvent.KEYCODE_DPAD_UP) -1 else 1)
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> if (down && e.repeatCount == 0) {
                val name = rows[at].name
                move(at, 0, follow = lifted)
                if (!lifted) Toast.makeText(this, tr(R.string.order_topped, name), Toast.LENGTH_SHORT).show()
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (down && e.repeatCount == 0) toggle(at)
            else -> return super.dispatchKeyEvent(e)
        }
        return true
    }

    /** A lifted row stands in the middle and the list flows under it; without lifting, the selection stays in place. */
    private fun move(from: Int, to: Int, follow: Boolean = true) {
        val n = to.coerceIn(0, rows.size - 1)
        if (n == from) return
        rows.add(n, rows.removeAt(from))
        moved = true
        if (rows[n].key == RowOrder.WATCH) movedWatch = true
        val h = list.selectedView?.height ?: 0
        Adapter.notifyDataSetChanged()
        if (follow) list.setSelectionFromTop(n, (list.height - h) / 2)
        else if (from + 1 < rows.size) list.setSelectionFromTop(from + 1, list.selectedView?.top ?: 0)
    }

    private fun toggle(at: Int) {
        val r = rows[at]
        val off = !r.hidden
        rows[at] = Home.Entry(r.key, r.name, r.category, off, r.count)
        Adapter.notifyDataSetChanged()
        RowEdit.hide(app, type, r, off)
    }

    private fun save() {
        lifted = false
        if (!moved) return
        moved = false
        RowEdit.save(app, type, rows.map { it.key }, movedWatch)
        movedWatch = false
    }

    override fun onPause() { save(); refresh(); super.onPause() }

    private fun reset() {
        AlertDialog.Builder(this).setTitle(tr(R.string.order_reset_ask)).setMessage(tr(R.string.order_reset_note, name(type)))
            .setPositiveButton(tr(R.string.restore)) { _, _ -> moved = false; movedWatch = false; app.settings.resetRows(type); app.changed(); load(); list.setSelection(0) }
            .setNegativeButton(tr(R.string.cancel), null).show()
    }

    private val Adapter = object : BaseAdapter() {
        override fun getCount() = rows.size + 1
        override fun getItem(position: Int) = rows.getOrNull(position)
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: row().apply {
                setPadding(dp(14), dp(9), dp(14), dp(9))
                addView(row().apply { addView(label(size = 16f)) }, params(0, WRAP, 1f)); addView(label(size = 13f, color = DIM))
            }
            val r = rows.getOrNull(position)
            val up = lifted && position == list.selectedItemPosition
            (((v as ViewGroup).getChildAt(0) as ViewGroup).getChildAt(0) as TextView).run { text = r?.let { if (it.count > 0) "${it.name} (${it.count})" else it.name } ?: tr(R.string.order_reset); setTextColor(if (up) ACCENT else if (r?.hidden == true) 0xFF7D8798.toInt() else TEXT); pin(r != null && !moved && r.key in pins) }
            (v.getChildAt(1) as TextView).text = when {
                r == null -> ""
                up -> tr(R.string.moving)
                else -> listOf(if (r.hidden) tr(R.string.hidden_row) else "", when (r.category?.kind) { Kind.LIVE -> "TV"; Kind.MOVIE -> tr(R.string.movies_low); Kind.SERIES -> tr(R.string.series_low); else -> "" })
                    .filter { it.isNotEmpty() }.joinToString("  ·  ")
            }
            return v
        }
    }

    companion object {
        val MODES get() = arrayOf(tr(R.string.mode_used), tr(R.string.sort_name), tr(R.string.mode_list), tr(R.string.mode_newest), tr(R.string.mode_own))
        val TYPES get() = listOf(Query.ANY to tr(R.string.everything), Kind.LIVE to "TV", Kind.MOVIE to tr(R.string.movies), Kind.SERIES to tr(R.string.series_many))
        fun name(type: Int) = TYPES.first { it.first == type }.second

        fun open(a: Activity, type: Int, key: String? = null) = a.startActivity(Intent(a, OrderActivity::class.java).putExtra("type", type).putExtra("key", key))

        /** The last two items of the tile menu. */
        fun options(a: Activity, key: String, done: () -> Unit): List<Pair<String, () -> Unit>> {
            val s = a.app.settings
            val pinned = key in s.rowPins(s.type)
            return listOf((if (pinned) tr(R.string.row_unpin) else tr(R.string.row_pin)) to {
                RowEdit.pin(a.app, s.type, key); done()
                Toast.makeText(a, if (pinned) tr(R.string.row_unpinned) else tr(R.string.row_pinned), Toast.LENGTH_SHORT).show()
            }, tr(R.string.arrange_rows) to { open(a, s.type, key) })
        }
    }
}
