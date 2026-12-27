package pl.szybkatv.ui

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.Build
import android.os.SystemClock
import android.view.View
import pl.szybkatv.R
import pl.szybkatv.tr

/**
 * Grey shapes in the place of what is still loading, with a light passing over them. [tall] is the height in pixels, or MATCH;
 * [shapes] lists the shapes for a given width and height. It moves only while it is on screen, because drawing asks for the next frame.
 */
@SuppressLint("ViewConstructor")
class Shimmer(context: Context, private val tall: Int, private val shapes: (Float, Float) -> List<RectF>) : View(context) {
    private var boxes = emptyList<RectF>()
    private val radius = context.dp(6).toFloat()
    private val band = context.dp(260).toFloat()
    private val light = LinearGradient(0f, 0f, band, 0f, intArrayOf(CARD, LIGHT, CARD), null, Shader.TileMode.CLAMP)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = light }
    private val move = Matrix()
    private val at = IntArray(2)
    /** The viewer may have turned animations off in Android; the shapes alone say enough then. */
    private val moves = Build.VERSION.SDK_INT < 26 || ValueAnimator.areAnimatorsEnabled()

    init { contentDescription = tr(R.string.loading) }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(MeasureSpec.getSize(w), if (tall == MATCH) MeasureSpec.getSize(h) else resolveSize(tall, h))

    override fun onSizeChanged(w: Int, h: Int, oldW: Int, oldH: Int) { boxes = shapes(w.toFloat(), h.toFloat()) }

    override fun onDraw(c: Canvas) {
        // One light for the whole screen: all views count its place from the same clock and the same edge.
        getLocationInWindow(at)
        val wide = resources.displayMetrics.widthPixels
        val part = if (moves) (SystemClock.uptimeMillis() % PERIOD) / PERIOD.toFloat() else 0f
        move.setTranslate(part * (wide + band) - band - at[0], 0f)
        light.setLocalMatrix(move)
        for (b in boxes) c.drawRoundRect(b, radius, radius, paint)
        if (moves) postInvalidateDelayed(FRAME)
    }

    companion object {
        private const val LIGHT = 0xFF3A4559.toInt()
        private const val PERIOD = 1400L
        private const val FRAME = 16L

        /** Lines of text, the last one shorter. */
        fun lines(count: Int, left: Float, top: Float, width: Float, step: Float, thick: Float) =
            List(count) { n -> val y = top + n * step + (step - thick) / 2; RectF(left, y, left + width * if (n == count - 1) 0.6f else 1f, y + thick) }

        /** Lines of a description in the place of [count] lines of text, each [step] pixels high. */
        fun text(context: Context, count: Int, step: Int) = Shimmer(context, count * step) { w, _ -> lines(count, 0f, 0f, w, step.toFloat(), step * 0.55f) }

        /** The cast: photos, or buttons with names when there will be no photos. */
        fun people(context: Context, small: Boolean, photos: Boolean): Shimmer {
            fun dp(v: Int) = context.dp(v).toFloat()
            if (!photos) return Shimmer(context, context.dp(34)) { w, _ -> fit(w, dp(90), dp(6)).map { RectF(it, 0f, it + dp(90), dp(34)) } }
            return Shimmer(context, PersonTile.height(context, small)) { w, _ ->
                val gap = dp(PersonTile.GAP); val wide = dp(PersonTile.WIDTH); val high = dp(PersonTile.HEIGHT)
                fit(w, wide + 2 * gap, dp(6)).flatMap { x ->
                    listOf(RectF(x + gap, gap, x + gap + wide, gap + high)) + if (small) emptyList() else lines(2, x + gap, gap + high + dp(4), wide, dp(15), dp(8))
                }
            }
        }

        /** Search results: a header and posters with a caption, as in [HitGrid]. */
        fun results(context: Context, room: Int) = Shimmer(context, MATCH) { _, h ->
            fun dp(v: Int) = context.dp(v).toFloat()
            val gap = dp(4); val wide = room / 5f; val tall = dp(Look.POSTER.height)
            val head = dp(28)
            listOf(RectF(gap, dp(9), dp(94), dp(22))) + (0..((h - head) / tall).toInt()).flatMap { r -> (0 until 5).flatMap { n ->
                val x = n * wide + gap; val y = head + r * tall + gap; val w = wide - 2 * gap
                listOf(RectF(x, y, x + w, y + dp(153))) + lines(2, x, y + dp(156), w, dp(15), dp(8))
            } }
        }

        /** The whole preview next to the results: the cover with a title, buttons, a description and the cast at the bottom. */
        fun preview(context: Context, photos: Boolean) = Shimmer(context, MATCH) { w, h ->
            fun dp(v: Int) = context.dp(v).toFloat()
            val x = dp(96)
            listOf(RectF(0f, 0f, dp(84), dp(122))) + lines(2, x, dp(2), w - x, dp(22), dp(14)) + lines(2, x, dp(52), w - x, dp(17), dp(9)) +
                listOf(RectF(0f, dp(130), dp(82), dp(162)), RectF(dp(88), dp(130), dp(180), dp(162))) + lines(5, 0f, dp(172), w, dp(17), dp(9)) +
                if (photos) fit(w, dp(PersonTile.WIDTH + 2 * PersonTile.GAP), dp(6)).map { RectF(it + dp(4), h - dp(PersonTile.HEIGHT + PersonTile.GAP), it + dp(4 + PersonTile.WIDTH), h - dp(PersonTile.GAP)) } else emptyList()
        }

        /** Seasons with episodes, as in [SeasonsView]. */
        fun seasons(context: Context, tile: Int) = Shimmer(context, MATCH) { w, h ->
            fun dp(v: Int) = context.dp(v).toFloat()
            val head = dp(27); val tall = dp(Look.RECENT.height); val left = dp(26); val gap = dp(4)
            (0..(h / (head + tall)).toInt()).flatMap { r ->
                val y = r * (head + tall)
                listOf(RectF(dp(30), y + dp(8), dp(120), y + dp(20))) + fit(w - left, tile.toFloat(), 0f).map { RectF(left + it + gap, y + head + gap, left + it + tile - gap, y + head + tall - gap) }
            }
        }

        /** A thin line above results that are already there while more are being looked for. */
        fun strip(context: Context) = Shimmer(context, context.dp(3)) { w, h -> listOf(RectF(0f, 0f, w, h)) }

        /** Left edges of shapes one after another, up to the one cut by the edge of the screen. */
        private fun fit(room: Float, wide: Float, gap: Float) = generateSequence(0f) { it + wide + gap }.takeWhile { it < room }.toList()
    }
}
