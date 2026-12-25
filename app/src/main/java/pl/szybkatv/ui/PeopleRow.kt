package pl.szybkatv.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.View
import android.widget.HorizontalScrollView
import pl.szybkatv.App
import pl.szybkatv.data.Person

/**
 * The cast: big photos, or just names when nobody has a photo. [small] is for the narrow panel of the search:
 * the name is on the photo and not below it, so that the description keeps its place.
 */
@SuppressLint("ViewConstructor")
class PeopleRow(context: Context, private val app: App, private val small: Boolean, private val pick: (Person) -> Unit) : HorizontalScrollView(context) {
    private val row = context.row()
    private var shown = ""
    /** Whether there are photos and not just names. */
    var photos = false
        private set
    /** The height of a tile with a photo. */
    val tall = PersonTile.height(context, small)

    init { isHorizontalScrollBarEnabled = false; isFocusable = false; addView(row) }

    /** The same people again change nothing, so the selection stays. */
    fun show(people: List<Person>) {
        val faces = app.tmdb.enabled && people.any { it.picture.isNotEmpty() }
        val key = "$faces\n" + Person.text(people)
        if (key == shown) return
        shown = key
        photos = faces
        for (n in 0 until row.childCount) (row.getChildAt(n) as? PersonTile)?.let(app.images::forget)
        row.removeAllViews()
        scrollTo(0, 0)
        for (p in people) row.addView(if (faces) PersonTile(app, context, p, small) { pick(p) } else name(p), params(WRAP, WRAP, right = context.dp(6)))
    }

    private fun name(p: Person) = context.button(p.name) { pick(p) }.apply {
        textSize = if (small) 11f else 13f
        if (small) setPadding(context.dp(11), context.dp(8), context.dp(11), context.dp(8))
    }

    /** Where the selection goes from below: the first person in sight. */
    fun enter(): View? = if (!isShown) null else (0 until row.childCount).map(row::getChildAt).firstOrNull { it.left >= scrollX }
}

/** One person: a photo or initials, the name and, below a photo, the role. */
@SuppressLint("ViewConstructor")
class PersonTile(app: App, context: Context, person: Person, private val over: Boolean, click: () -> Unit) : View(context), Images.Canvas {
    private fun dp(v: Float) = v * resources.displayMetrics.density
    private val gap = context.dp(GAP).toFloat()
    private val radius = dp(8f)
    private val tall = height(context, over)
    private val box = RectF(gap, gap, gap + context.dp(WIDTH), gap + context.dp(HEIGHT))
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val copy = Paint()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = dp(3f); color = TEXT }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG)
    private val initials = person.initials
    private val big = text(context, 26f, TEXT).apply { typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
    private val name = lines(person.name, text(context, if (over) ROLE else NAME, TEXT), 2)
    private val role = if (over || person.role.isEmpty()) null else lines(person.role, text(context, ROLE, DIM), 1)
    private var picture: Bitmap? = null

    init {
        isFocusable = true
        contentDescription = listOf(person.name, person.role).filter { it.isNotEmpty() }.joinToString(", ")
        setOnClickListener { click() }
        if (over) {
            // As on wide tiles: 75% black under the text is enough even on a white photo.
            val top = box.bottom - name.height - dp(24f)
            shade.shader = LinearGradient(0f, top, 0f, box.bottom, intArrayOf(0, 0xBF000000.toInt(), 0xBF000000.toInt()), floatArrayOf(0f, 0.4f, 1f), Shader.TileMode.CLAMP)
        }
        if (person.picture.isNotEmpty()) app.images.art(this, Images.Art(listOf(person.picture), Images.Style.POSTER, box.width().toInt(), box.height().toInt()))
    }

    private fun lines(s: String, p: TextPaint, max: Int) = StaticLayout.Builder.obtain(s, 0, s.length, p, box.width().toInt() - 2 * context.dp(2))
        .setIncludePad(false).setMaxLines(max).setEllipsize(TextUtils.TruncateAt.END).build()

    override fun show(b: Bitmap?) { if (picture !== b) { picture = b; invalidate() } }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension((box.right + gap).toInt(), tall)

    override fun onFocusChanged(gain: Boolean, direction: Int, from: android.graphics.Rect?) { super.onFocusChanged(gain, direction, from); invalidate() }

    override fun onDraw(c: Canvas) {
        val p = picture
        if (p != null) c.drawBitmap(p, box.left, box.top, copy)
        else {
            fill.color = ACTIVE
            c.drawRoundRect(box, radius, radius, fill)
            c.drawText(initials, box.centerX(), box.top + box.height() * (if (over) 0.36f else 0.5f) - (big.ascent() + big.descent()) / 2, big)
        }
        if (over) c.drawRoundRect(box, radius, radius, shade)
        c.save()
        c.translate(box.left + dp(2f), if (over) box.bottom - name.height - dp(4f) else box.bottom + dp(4f))
        name.draw(c)
        role?.let { c.translate(0f, name.height.toFloat()); it.draw(c) }
        c.restore()
        if (isFocused) { val e = dp(1.5f); c.drawRoundRect(e, e, width - e, height - e, radius + dp(2f), radius + dp(2f), line) }
    }

    companion object {
        private const val WIDTH = 76
        private const val HEIGHT = 100
        private const val GAP = 4
        private const val NAME = 11.5f
        private const val ROLE = 11f

        private fun text(context: Context, size: Float, color: Int) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, context.resources.displayMetrics)
            this.color = color
        }

        /** All tiles are equally tall, whatever the length of the name. */
        fun height(context: Context, over: Boolean): Int {
            val photo = context.dp(HEIGHT + 2 * GAP)
            if (over) return photo
            fun line(size: Float) = text(context, size, TEXT).fontMetricsInt.let { it.descent - it.ascent }
            return photo + context.dp(6) + 2 * line(NAME) + line(ROLE)
        }
    }
}
