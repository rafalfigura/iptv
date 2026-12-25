package pl.szybkatv.ui

import android.content.Context
import android.view.View
import android.widget.LinearLayout

/** A thin progress bar; disappears at zero. */
class Bar(context: Context) : LinearLayout(context) {
    private val done = View(context).apply { setBackgroundColor(ACCENT) }
    private val rest = View(context)
    init {
        setBackgroundColor(0x99000000.toInt())
        addView(done, params(0, MATCH, 0f)); addView(rest, params(0, MATCH, 1f))
    }
    fun show(part: Float) {
        visible(part > 0f)
        val p = part.coerceIn(0f, 1f)
        (done.layoutParams as LayoutParams).weight = p
        (rest.layoutParams as LayoutParams).weight = 1f - p
        done.requestLayout()
    }
}
