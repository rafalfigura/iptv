package pl.szybkatv.ui

import android.app.Activity
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.StateListDrawable
import android.text.TextUtils
import android.util.AttributeSet
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.GridView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import pl.szybkatv.App
import pl.szybkatv.R
import pl.szybkatv.tr

const val BG = 0xFF0E1116.toInt()
const val PANEL = 0xFF171C24.toInt()
const val CARD = 0xFF222936.toInt()
const val ACCENT = 0xFF6AA6FF.toInt()
const val TEXT = 0xFFF2F5FA.toInt()
const val DIM = 0xFFB4BECD.toInt()
/** Selected but without focus. */
const val ACTIVE = 0xFF35507C.toInt()
const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

val Activity.app get() = application as App
fun Context.dp(v: Int) = (v * resources.displayMetrics.density + 0.5f).toInt()

fun Context.box(color: Int, radius: Int = 8, stroke: Int = 0, strokeColor: Int = ACCENT) = GradientDrawable().apply {
    setColor(color)
    cornerRadius = dp(radius).toFloat()
    if (stroke > 0) setStroke(dp(stroke), strokeColor)
}

/** Focus: a white frame separated from the content, so that it is visible on every cover. */
fun Context.focusBox(color: Int, radius: Int = 8): Drawable = LayerDrawable(arrayOf(box(0, radius + 3, 3, TEXT), InsetDrawable(box(color, radius), dp(4))))

/** Tile background: the same padding with and without the frame, so the content does not jump. */
fun Context.tileBox(color: Int, radius: Int = 8) = StateListDrawable().apply {
    addState(intArrayOf(android.R.attr.state_focused), focusBox(color, radius))
    addState(intArrayOf(), InsetDrawable(box(color, radius), dp(4)))
}

fun Context.label(text: CharSequence = "", size: Float = 16f, color: Int = TEXT, lines: Int = 1, bold: Boolean = false) =
    TextView(this).apply {
        this.text = text
        textSize = size
        setTextColor(color)
        if (lines > 0) { maxLines = lines; ellipsize = TextUtils.TruncateAt.END }
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

/** A button with a clear highlight for the remote; "activated" means the selected tab. */
fun Context.button(text: CharSequence, onClick: () -> Unit) = Button(this).apply {
    this.text = text
    isAllCaps = false
    textSize = 15f
    setTextColor(TEXT)
    stateListAnimator = null
    minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
    background = StateListDrawable().apply {
        addState(intArrayOf(android.R.attr.state_focused), focusBox(CARD))
        addState(intArrayOf(android.R.attr.state_activated), box(ACTIVE))
        addState(intArrayOf(), box(CARD))
    }
    setPadding(dp(16), dp(10), dp(16), dp(10)) // after the background, because the focus frame has its own padding
    setOnClickListener { onClick() }
}

fun params(w: Int, h: Int, weight: Float = 0f, left: Int = 0, top: Int = 0, right: Int = 0, bottom: Int = 0) =
    LinearLayout.LayoutParams(w, h, weight).apply { setMargins(left, top, right, bottom) }

fun Context.row(vararg views: View) = LinearLayout(this).apply {
    orientation = LinearLayout.HORIZONTAL
    gravity = android.view.Gravity.CENTER_VERTICAL
    views.forEach { addView(it) }
}

fun Context.column(vararg views: View) = LinearLayout(this).apply {
    orientation = LinearLayout.VERTICAL
    views.forEach { addView(it) }
}

/** Buttons one after another; those that do not fit go to the next line. */
class Flow(context: Context) : ViewGroup(context) {
    private val gap = context.dp(6)

    /** Goes through the places of all buttons and returns the height. */
    private fun place(room: Int, put: (View, Int, Int) -> Unit): Int {
        var x = 0; var y = 0; var line = 0
        for (n in 0 until childCount) {
            val v = getChildAt(n)
            if (v.visibility == GONE) continue
            if (x > 0 && x + v.measuredWidth > room) { x = 0; y += line + gap; line = 0 }
            put(v, x, y)
            x += v.measuredWidth + gap; line = maxOf(line, v.measuredHeight)
        }
        return y + line
    }

    override fun onMeasure(w: Int, h: Int) {
        val room = MeasureSpec.getSize(w)
        for (n in 0 until childCount) getChildAt(n).measure(MeasureSpec.makeMeasureSpec(room, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED)
        setMeasuredDimension(room, resolveSize(place(room) { _, _, _ -> }, h))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) { place(r - l) { v, x, y -> v.layout(x, y, x + v.measuredWidth, y + v.measuredHeight) } }
}

/** A small pin after the text of a pinned row. */
fun TextView.pin(on: Boolean) {
    val icon = if (on) context.getDrawable(pl.szybkatv.R.drawable.ic_pin)!!.mutate().apply { setTint(DIM); setBounds(0, 0, context.dp(13), context.dp(13)) } else null
    setCompoundDrawablesRelative(null, null, icon, null)
    compoundDrawablePadding = context.dp(7)
    contentDescription = if (on) tr(R.string.row_pinned_desc, text) else null
}

fun View.visible(on: Boolean) { visibility = if (on) View.VISIBLE else View.GONE }

/** An ordinary ListView jumps to the nearest row after regaining focus; this one remembers the position. */
class StableList(context: Context, attrs: AttributeSet? = null) : ListView(context, attrs) {
    init {
        // Without focus the selected row is only outlined, so that a single element glows on screen.
        selector = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), context.box(CARD, stroke = 3, strokeColor = TEXT))
            addState(intArrayOf(), context.box(0))
        }
        divider = null
        isVerticalScrollBarEnabled = false
        cacheColorHint = Color.TRANSPARENT
    }
    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) =
        super.onFocusChanged(gainFocus, direction, null)
}

class StableGrid(context: Context, attrs: AttributeSet? = null) : GridView(context, attrs) {
    init {
        selector = context.box(0, stroke = 3, radius = 11, strokeColor = TEXT)
        isDrawSelectorOnTop = true
        isVerticalScrollBarEnabled = false
        cacheColorHint = Color.TRANSPARENT
    }
    override fun onFocusChanged(gainFocus: Boolean, direction: Int, previouslyFocusedRect: Rect?) =
        super.onFocusChanged(gainFocus, direction, null)
}

const val GOOD = 0xFF35C46A.toInt()
const val BAD = 0xFFFF5A52.toInt()
const val WAIT = 0xFFE7B93C.toInt()
