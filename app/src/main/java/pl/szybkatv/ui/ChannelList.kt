package pl.szybkatv.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import pl.szybkatv.data.Item
import pl.szybkatv.data.Programme
import pl.szybkatv.R
import pl.szybkatv.tr

/**
 * Channels over the picture with what is on them now. [PlayerActivity] moves the selection, so the list needs no focus,
 * and a held key never outruns the rows. A playlist can have thousands of channels, so only the visible part is read.
 */
@SuppressLint("ViewConstructor")
class ChannelList(private val activity: Activity) : LinearLayout(activity) {
    private val app = activity.app
    private val row = activity.dp(49)
    private var ids = LongArray(0)
    private var playing = -1
    /** The selected place in the queue. */
    var at = -1
        private set
    val isOpen get() = visibility == View.VISIBLE

    private val known = HashMap<Long, Item>()
    private val now = HashMap<String, Programme>()
    private val asked = HashSet<Int>()
    /** Answers to questions from an earlier opening are thrown away. */
    private var turn = 0
    private var digits = 0

    private val lines = LinearLayoutManager(activity)
    private val rows = Rows()
    private val list = RecyclerView(activity).apply {
        layoutManager = lines; adapter = rows; itemAnimator = null
        setHasFixedSize(true)
        isFocusable = false; descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
    }

    init {
        orientation = VERTICAL
        background = activity.box(PANEL, 9)
        setPadding(activity.dp(8), activity.dp(12), activity.dp(8), activity.dp(8))
        addView(activity.label(tr(R.string.channels), 13f, DIM, bold = true), params(MATCH, WRAP, left = activity.dp(10), bottom = activity.dp(8)))
        addView(list, params(MATCH, 0, 1f))
    }

    fun open(channels: LongArray, index: Int) {
        ids = channels; playing = index; at = index
        turn++
        known.clear(); now.clear(); asked.clear()
        digits = activity.label("0".repeat("${ids.size}".length), 13f).paint.measureText("0".repeat("${ids.size}".length)).toInt() + activity.dp(2)
        rows.notifyDataSetChanged()
        visible(true)
        middle()
    }

    fun close() { if (isOpen) { turn++; visible(false) } }

    /** Past the end it goes round, but a held key stops there. */
    fun move(by: Int, held: Boolean) {
        val n = ids.size
        if (n == 0) return
        val to = if (held) (at + by).coerceIn(0, n - 1) else ((at + by) % n + n) % n
        if (to == at) return
        val was = at
        at = to
        rows.notifyItemChanged(was); rows.notifyItemChanged(to)
        middle()
    }

    /** The selected row stays in the middle, so both neighbours are always in sight. */
    private fun middle() {
        // Before the first layout the height comes from the screen: margins, padding and the header take 80 dp.
        val h = if (list.height > 0) list.height else resources.displayMetrics.heightPixels - activity.dp(80)
        lines.scrollToPositionWithOffset(at, (h - row) / 2)
    }

    private fun ask(page: Int) {
        if (!asked.add(page)) return
        val from = page * PAGE
        val slice = ids.copyOfRange(from, minOf(from + PAGE, ids.size)).asList()
        val t = turn
        app.read {
            val items = app.db.items(slice)
            app.ui { if (t == turn) { items.forEach { known[it.id] = it }; rows.notifyItemRangeChanged(from, slice.size) } }
            val on = app.guide.now(items.map { it.key })
            if (on.isNotEmpty()) app.ui { if (t == turn) { now.putAll(on); rows.notifyItemRangeChanged(from, slice.size) } }
        }
    }

    private class Holder(view: View, val number: TextView, val name: TextView, val programme: TextView) : RecyclerView.ViewHolder(view)

    private inner class Rows : RecyclerView.Adapter<Holder>() {
        override fun getItemCount() = ids.size
        override fun onCreateViewHolder(parent: ViewGroup, type: Int): Holder {
            val number = activity.label(size = 13f).apply { gravity = Gravity.END }
            val name = activity.label(size = 14f, bold = true)
            val programme = activity.label(size = 12f)
            val v = activity.row().apply {
                layoutParams = RecyclerView.LayoutParams(MATCH, row)
                setPadding(activity.dp(10), 0, activity.dp(10), 0)
                addView(number, params(WRAP, WRAP, right = activity.dp(12)))
                addView(activity.column(name, programme), params(0, WRAP, 1f))
            }
            return Holder(v, number, name, programme)
        }

        override fun onBindViewHolder(h: Holder, position: Int) {
            val i = known[ids[position]]
            if (i == null) ask(position / PAGE)
            val selected = position == at
            h.number.minWidth = digits
            h.number.text = "${position + 1}"
            h.name.text = i?.name ?: "…"
            val p = i?.let { now[it.key] }
            h.programme.text = p?.title.orEmpty()
            h.programme.visible(p != null)
            h.itemView.background = if (selected) activity.box(TEXT) else if (position == playing) activity.box(ACTIVE) else null
            h.itemView.isSelected = selected
            val color = if (selected) BG else TEXT
            h.number.setTextColor(color); h.name.setTextColor(color)
            h.programme.setTextColor(if (selected) CARD else DIM)
        }
    }

    private companion object { const val PAGE = 30 }
}
