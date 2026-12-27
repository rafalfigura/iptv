package pl.szybkatv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View

/** A thin progress bar; disappears at zero. A change only redraws it, so it can move with every frame. */
class Bar(context: Context) : View(context) {
    private val paint = Paint().apply { color = ACCENT }
    private var part = 0f
    init { setBackgroundColor(0x99000000.toInt()) }
    fun show(part: Float) {
        visible(part > 0f)
        val p = part.coerceIn(0f, 1f)
        if (p != this.part) { this.part = p; invalidate() }
    }
    override fun onDraw(canvas: Canvas) = canvas.drawRect(0f, 0f, width * part, height.toFloat(), paint)
}
