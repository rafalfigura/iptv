package pl.szybkatv.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import pl.szybkatv.core.Seek
import pl.szybkatv.data.Item
import pl.szybkatv.R
import pl.szybkatv.tr

/** An item of the selection panel; without [act] it is a header. */
class Choice(val text: String, val on: Boolean = false, val act: (() -> Unit)? = null)

/** A tile in the row under the bar: an episode like the one on the series screen, or a move to another season. */
class EpisodeTile(val item: Item, val note: String, val current: Boolean, val act: () -> Unit)

/** The player's views. [PlayerActivity] decides what happens on a press. */
@SuppressLint("ViewConstructor")
class PlayerUi(private val activity: Activity, live: Boolean) : FrameLayout(activity) {
    private fun dp(v: Int) = activity.dp(v)
    private fun text(size: Float, color: Int = TEXT, bold: Boolean = false, lines: Int = 1) = activity.label(size = size, color = color, bold = bold, lines = lines)

    // top
    val title = text(16f, bold = true)
    val data = text(12f, DIM)
    private val dot = View(activity)
    private val vpn = text(12f)
    private val top = activity.row(activity.column(title, data)).apply {
        setBackgroundColor(BG); setPadding(dp(30), dp(18), dp(30), dp(12))
        getChildAt(0).layoutParams = params(0, WRAP, 1f)
        addView(dot, params(dp(9), dp(9), right = dp(6))); addView(vpn, params(WRAP, WRAP, right = dp(16)))
        addView(TextClock(activity).apply { format24Hour = "HH:mm"; format12Hour = "HH:mm"; textSize = 15f; setTextColor(TEXT) })
    }

    // bottom
    val time = text(13f)
    val total = text(13f, DIM)
    /** When the film will be over. */
    val end = text(13f, DIM)
    val bar = Bar(activity).apply { setBackgroundColor(0xFF3A4455.toInt()) }
    val channel = text(20f, bold = true)
    val programme = text(13f)
    val next = text(12f, DIM)
    private val buttons = activity.row()
    private val seasonTitle = text(14f, bold = true)
    private val strip = Strip()
    private val bottom = activity.column().apply {
        setBackgroundColor(BG); setPadding(dp(30), dp(12), dp(30), dp(15))
        if (live) {
            addView(channel); addView(programme, params(MATCH, WRAP, top = dp(2)))
            addView(bar, params(MATCH, dp(4), top = dp(6), bottom = dp(4))); addView(next)
        } else addView(activity.row().apply { addView(time); addView(bar, params(0, dp(6), 1f, left = dp(12), right = dp(12))); addView(total); addView(end, params(WRAP, WRAP, left = dp(12))) })
        addView(buttons, params(MATCH, dp(36), top = dp(10)))
        addView(seasonTitle, params(MATCH, WRAP, top = dp(10), bottom = dp(2)))
        // The row sticks out at the sides, so that tiles line up with the title and the selected one is not cut off.
        clipToPadding = false; clipChildren = false
        addView(strip, params(MATCH, dp(LOOK.height), left = -dp(30), right = -dp(30)))
    }

    private val message = text(18f, lines = 4).apply { gravity = Gravity.CENTER; background = context.box(PANEL, 9); setPadding(dp(28), dp(18), dp(28), dp(18)); visible(false) }
    private val panelRows = activity.column()
    private val panel = ScrollView(activity).apply { background = context.box(PANEL, 9); setPadding(dp(8), dp(10), dp(8), dp(10)); isFocusable = false; addView(panelRows); visible(false) }
    private val ask = activity.column().apply { background = context.box(PANEL, 9); setPadding(dp(22), dp(18), dp(22), dp(18)); visible(false) }
    private val card = activity.column().apply { background = context.box(PANEL, 9); setPadding(dp(16), dp(12), dp(16), dp(12)); visible(false) }

    /** The time above the bar while seeking. Its size is fixed, so a new text does not lay out the screen again. */
    private val mark = text(17f, bold = true).apply { gravity = Gravity.CENTER; background = context.box(PANEL, 9); visible(false) }

    val channels = ChannelList(activity).apply { visible(false) }

    init {
        addView(top, LayoutParams(MATCH, WRAP, Gravity.TOP)); addView(bottom, LayoutParams(MATCH, WRAP, Gravity.BOTTOM))
        addView(mark, LayoutParams(dp(MARK), dp(36)))
        addView(message, LayoutParams(WRAP, WRAP, Gravity.CENTER).apply { setMargins(dp(120), 0, dp(120), 0) })
        addView(card, LayoutParams(dp(285), WRAP, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(30), dp(30)) })
        addView(ask, LayoutParams(dp(360), WRAP, Gravity.CENTER))
        addView(panel, LayoutParams(dp(285), WRAP, Gravity.END or Gravity.CENTER_VERTICAL).apply { setMargins(0, dp(20), dp(30), dp(20)) })
        addView(channels, LayoutParams(dp(300), MATCH, Gravity.END).apply { setMargins(0, dp(16), dp(16), dp(16)) })
        top.visible(false); bottom.visible(false); episodes("", emptyList())
    }

    /** Only the bar after a channel change or while seeking; buttons join when the viewer presses OK. */
    enum class Mode { HIDDEN, PEEK, FULL }
    var mode = Mode.HIDDEN
        private set

    fun show(m: Mode) {
        if (m == mode) return
        val was = mode
        mode = m
        top.visible(m == Mode.FULL); bottom.visible(m != Mode.HIDDEN)
        buttons.visible(m == Mode.FULL)
        strip.visible(m == Mode.FULL && strip.tiles.isNotEmpty()); seasonTitle.visible(strip.visibility == View.VISIBLE)
        if (m == Mode.FULL && was != Mode.FULL) { strip.toCurrent(); (buttons.findViewWithTag<View>(START) ?: buttons.getChildAt(0))?.requestFocus() }
    }

    /** Moves the bar and the time above it; called with every frame while seeking. */
    fun seeking(part: Float, time: String) {
        bar.show(part)
        bar.visibility = View.VISIBLE
        if (mark.text.toString() != time) mark.text = time
        // Right after the bar appears it has no place yet; the next frame has it.
        if (bottom.top <= 0 || bar.width <= 0) return
        val at = (bar.parent as View).left + bar.left + part.coerceIn(0f, 1f) * bar.width
        mark.translationX = (at - dp(MARK) / 2f).coerceIn(dp(30).toFloat(), (width - dp(30) - dp(MARK)).toFloat())
        mark.translationY = (bottom.top - dp(36 + 8)).toFloat()
        mark.visible(true)
    }
    fun seekingDone() = mark.visible(false)

    fun link(ok: Boolean, problem: String, place: String) {
        dot.background = context.box(if (problem.isEmpty()) GOOD else if (ok) WAIT else BAD, radius = 5)
        vpn.text = if (problem.isEmpty()) place else "Surfshark: $problem"
    }

    fun say(s: String) { message.text = s; message.visible(s.isNotEmpty()) }

    /** Buttons on the left and on the right; the first one with [start] gets focus on opening. */
    fun buttons(left: List<Pair<String, () -> Unit>>, right: List<Pair<String, () -> Unit>>, start: Int) {
        val at = buttons.focusedChild?.let(buttons::indexOfChild) ?: -1
        val all = left + right
        if (buttons.childCount == all.size + 1) {
            // Only the text has changed, e.g. "Pauza" to "Odtwórz": focus stays in place.
            var n = 0
            for (i in 0 until buttons.childCount) (buttons.getChildAt(i) as? Button)?.let { b -> val (t, f) = all[n++]; b.text = t; b.setOnClickListener { f() } }
            fit(all.map { it.first })
            return
        }
        buttons.removeAllViews()
        fun add(p: Pair<String, () -> Unit>, first: Boolean) = buttons.addView(context.button(p.first, p.second).apply {
            // Background first: the focus frame has its own padding and would overwrite that of the button.
            if (first) { tag = START; background = accent() }
            textSize = 13f; setPadding(dp(14), 0, dp(14), 0)
        }, params(WRAP, MATCH, right = dp(6)))
        left.forEachIndexed { i, p -> add(p, i == start) }
        buttons.addView(View(context), params(0, 1, 1f))
        right.forEach { add(it, false) }
        fit(all.map { it.first })
        // The row wraps around: left from the first button are Subtitles and Audio, without going through all of them.
        val ends = (0 until buttons.childCount).map(buttons::getChildAt).filterIsInstance<Button>()
        if (ends.size > 1) {
            ends.forEach { it.id = View.generateViewId() }
            ends.first().nextFocusLeftId = ends.last().id
            ends.last().nextFocusRightId = ends.first().id
        }
        if (at >= 0) buttons.getChildAt(at.coerceAtMost(buttons.childCount - 1))?.requestFocus()
    }

    /** With long names of tracks and versions the buttons first get narrower, then the favourites are left with one word, and in the end with the star alone. */
    private fun fit(names: List<String>) {
        val all = (0 until buttons.childCount).map(buttons::getChildAt).filterIsInstance<Button>()
        val room = resources.displayMetrics.widthPixels - dp(60)
        for (step in 0..2) {
            var sum = 0
            all.forEachIndexed { i, b ->
                val star = names[i].take(1).takeIf { it == "★" || it == "☆" }
                b.text = if (star == null || step == 0) names[i] else if (step == 1) tr(R.string.star_favourite, star) else star
                b.contentDescription = if (star == null) null else names[i].drop(2)
                val side = dp(if (step == 0) 14 else 8)
                b.setPadding(side, 0, side, 0)
                b.measure(MeasureSpec.UNSPECIFIED, MeasureSpec.UNSPECIFIED)
                sum += b.measuredWidth + (if (i > 0) dp(6) else 0)
            }
            if (sum <= room) return
        }
    }

    private fun accent() = android.graphics.drawable.StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), context.focusBox(0xFF2F62B5.toInt()))
        addState(intArrayOf(), context.box(0xFF2F62B5.toInt()))
    }

    // --- episodes ---

    fun episodes(title: String, tiles: List<EpisodeTile>) {
        seasonTitle.text = title
        strip.show(tiles)
        val on = mode == Mode.FULL && tiles.isNotEmpty()
        strip.visible(on); seasonTitle.visible(on)
    }

    fun focusEpisodes() = strip.toCurrent(focus = true)

    /** Whether the last key was held; set by the screen. */
    var held = false

    private inner class Strip : RowList(activity, { false }, { held }) {
        var tiles = emptyList<EpisodeTile>()
        private val width = (resources.displayMetrics.widthPixels - dp(52)) / LOOK.columns

        init {
            layoutManager = LinearLayoutManager(activity, LinearLayoutManager.HORIZONTAL, false)
            clipChildren = false
        }
        private val cards = object : Adapter<ViewHolder>() {
            override fun getItemCount() = tiles.size
            override fun onCreateViewHolder(parent: ViewGroup, type: Int): ViewHolder {
                val v = Tile(activity.app, activity, LOOK, this@Strip.width, icon = false).apply { layoutParams = LayoutParams(this@Strip.width, MATCH) }
                return object : ViewHolder(v) {}.also { h -> v.setOnClickListener { tiles.getOrNull(h.bindingAdapterPosition)?.act?.invoke() } }
            }
            override fun onBindViewHolder(h: ViewHolder, position: Int) {
                val t = tiles[position]
                (h.itemView as Tile).apply { bind(t.item, null, t.note); current = t.current }
            }
        }.also { adapter = it }

        fun show(l: List<EpisodeTile>) {
            val same = l.size == tiles.size && !hasPendingAdapterUpdates()
            tiles = l
            if (same) cards.notifyItemRangeChanged(0, l.size, this) else { cards.notifyDataSetChanged(); toCurrent() }
        }

        /** The row starts from the episode that is playing. */
        fun toCurrent(focus: Boolean = false) {
            last = tiles.indexOfFirst { it.current }.coerceAtLeast(0)
            (layoutManager as LinearLayoutManager).scrollToPositionWithOffset(last, 0)
            if (focus) post { findViewHolderForAdapterPosition(last)?.itemView?.requestFocus() }
        }
        override fun focusSearch(focused: View, direction: Int): View? = when (direction) {
            View.FOCUS_UP -> buttons.findViewWithTag(START) ?: focused
            View.FOCUS_DOWN -> focused
            else -> super.focusSearch(focused, direction)
        }
    }

    // --- panel, question, card ---

    /** From an open panel, question or card the arrow keys do not go out to the buttons underneath. */
    override fun focusSearch(focused: View?, direction: Int): View? {
        val open = listOf<ViewGroup>(ask, panel, card).firstOrNull { it.visibility == View.VISIBLE && it.hasFocus() }
        return if (open == null || focused == null) super.focusSearch(focused, direction)
        else android.view.FocusFinder.getInstance().findNextFocus(open, focused, direction) ?: focused
    }

    val panelOpen get() = panel.visibility == View.VISIBLE
    private var before: View? = null

    fun panel(rows: List<Choice>) {
        if (!panelOpen) before = buttons.focusedChild
        panelRows.removeAllViews()
        for (r in rows) {
            val act = r.act
            if (act == null) panelRows.addView(text(10f, 0xFF9AA6B8.toInt(), bold = true).apply { text = r.text.uppercase() }, params(MATCH, WRAP, left = dp(10), top = dp(6), bottom = dp(4)))
            else panelRows.addView(choice(r, act), params(MATCH, dp(38)))
        }
        panelRows.addView(choice(Choice(tr(R.string.close)), ::closePanel), params(MATCH, dp(38), top = dp(6)))
        panel.visible(true)
        val all = (0 until panelRows.childCount).map(panelRows::getChildAt)
        (all.firstOrNull { it.isActivated } ?: all.first { it.isFocusable }).requestFocus()
    }

    private fun choice(r: Choice, act: () -> Unit) = text(14f).apply {
        text = r.text; gravity = Gravity.CENTER_VERTICAL; isFocusable = true; isActivated = r.on
        val color = if (r.on) TEXT else CARD
        // A white frame disappears on a light row, so focus has a gap and the accent colour here.
        background = android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), if (r.on) context.box(TEXT, stroke = 3) else context.focusBox(color))
            addState(intArrayOf(), android.graphics.drawable.InsetDrawable(context.box(color), dp(3)))
        }
        setPadding(dp(16), 0, dp(12), 0)
        if (r.on) setTextColor(BG)
        setOnClickListener { act() }
    }

    fun closePanel() {
        panel.visible(false)
        (before?.takeIf { it.isShown } ?: buttons.getChildAt(0))?.requestFocus()
    }

    val asking get() = ask.visibility == View.VISIBLE

    fun ask(title: String, text: String, first: Pair<String, () -> Unit>, second: Pair<String, () -> Unit>) { channels.close(); box(ask, title, text, first, second) }
    fun closeAsk() = ask.visible(false)

    val cardOpen get() = card.visibility == View.VISIBLE
    fun card(title: String, text: String, first: Pair<String, () -> Unit>, second: Pair<String, () -> Unit>) {
        if (cardOpen) (card.getChildAt(0) as TextView).text = title else box(card, title, text, first, second)
    }
    fun closeCard() = card.visible(false)

    private fun box(into: LinearLayout, title: String, sub: String, first: Pair<String, () -> Unit>, second: Pair<String, () -> Unit>) {
        into.removeAllViews()
        into.addView(text(16f, bold = true).apply { text = title }); into.addView(text(12f, DIM, lines = 2).apply { text = sub }, params(MATCH, WRAP, top = dp(4), bottom = dp(12)))
        into.addView(activity.row().apply { for (p in listOf(first, second)) addView(context.button(p.first, p.second).apply { textSize = 13f; setPadding(dp(14), dp(9), dp(14), dp(9)) }, params(WRAP, WRAP, right = dp(8))) })
        into.visible(true)
        (into.getChildAt(2) as ViewGroup).getChildAt(0).requestFocus()
    }

    private companion object { const val START = "start"; const val MARK = 96; val LOOK = Look.RECENT }
}
