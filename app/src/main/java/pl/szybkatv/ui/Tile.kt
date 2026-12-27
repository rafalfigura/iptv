package pl.szybkatv.ui

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import pl.szybkatv.App
import pl.szybkatv.core.Airing
import pl.szybkatv.core.Airings
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Quality
import pl.szybkatv.core.Seek
import pl.szybkatv.data.Item
import pl.szybkatv.data.Programme
import pl.szybkatv.R
import pl.szybkatv.Texts
import pl.szybkatv.tr
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

val KIND_LABEL get() = arrayOf("TV", tr(R.string.movie_mark), tr(R.string.series_mark))

private val HOUR = SimpleDateFormat("HH:mm", Locale.ROOT)
/** Main thread only. */
fun hour(at: Long): String = HOUR.format(Date(at))
fun hours(p: Programme) = "${hour(p.start)}–${hour(p.end)}"

/** A picture with a replacement tile: the name on a colour until there is a cover. */
@SuppressLint("ViewConstructor")
class Cover(private val app: App, context: Context, private val w: Int, private val h: Int, size: Float = 12f) : FrameLayout(context) {
    private inner class Picture(context: Context) : ImageView(context) {
        override fun setImageBitmap(bm: Bitmap?) { super.setImageBitmap(bm); /* the title does not show through from under the logo */ stand.visible(bm == null) }
    }
    private val stand = context.label(size = size, lines = 4, bold = true).apply { gravity = Gravity.CENTER; setPadding(context.dp(4), context.dp(4), context.dp(4), context.dp(4)) }
    private val picture = Picture(context)

    init {
        addView(stand, LayoutParams(MATCH, MATCH)); addView(picture, LayoutParams(MATCH, MATCH))
    }

    /** A broadcast from the TV guide: its picture, and without one the logo of the channel. */
    fun bind(a: Airing) {
        stand.text = a.title
        stand.setBackgroundColor(CARD)
        val urls = Tile.pictures(a, wide = false)
        picture.scaleType = if (urls.isEmpty()) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        picture.setPadding(0, 0, 0, 0)
        app.images.load(picture, urls.firstOrNull() ?: a.showings[0].logo, w, h, urls.getOrNull(1).orEmpty())
    }

    fun bind(i: Item?) {
        stand.text = i?.name.orEmpty()
        stand.setBackgroundColor(CARD)
        val live = i?.kind == Kind.LIVE
        val pad = if (live) context.dp(3) else 0
        picture.scaleType = if (live) ImageView.ScaleType.FIT_CENTER else ImageView.ScaleType.CENTER_CROP
        picture.setPadding(pad, pad, pad, pad)
        app.images.load(picture, i?.cover.orEmpty(), w, h, i?.tmdb.orEmpty())
    }
}

/** Tile shape: how many in a row and the height in dp including the frame. */
enum class Look(val columns: Int, val height: Int) { RECENT(5, 100), TODAY(5, 100), POSTER(8, 199), CHANNEL(6, 100) }

/**
 * One tile for all screens. With a picture: the picture on the whole field. Without one: a calm dark field with a big title.
 * A channel: the same field with the logo in the middle. Only a small icon in the corner shows the type. It draws itself, and everything costly is made when an item is bound or in the background.
 */
@SuppressLint("ViewConstructor")
class Tile(private val app: App, context: Context, private val look: Look, width: Int, private val frame: Boolean = true, private val icon: Boolean = true) : View(context), Images.Canvas {
    private fun dp(v: Float) = v * resources.displayMetrics.density
    private val gap = context.dp(4).toFloat()
    private val radius = dp(8f)
    private val pad = dp(8f)
    private val box = RectF(gap, gap, width - gap, context.dp(look.height) - gap)
    private val poster = look == Look.POSTER
    /** The picture field: on a poster without the space for the caption, on a wide tile all of it. */
    private val pictureW = (width - 2 * gap).toInt()
    private val pictureH = if (poster) context.dp(153) else box.height().toInt()

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val copy = Paint()
    private val small = text(if (poster) 12f else 12.5f, bold = !poster)
    private val tiny = text(11f, bold = false)
    private val large = text(if (poster) 15f else 14.5f, bold = true)
    private val part = RectF()
    private val mark = text(10f, bold = true)
    private var tag = ""
    private var tagWidth = 0f

    private var item: Item? = null
    private var air: Airing? = null
    private var picture: Bitmap? = null
    private var name = ""
    private var info = ""
    /** The rating next to the line of details of a poster, when there is room for both. */
    private var rate = ""
    private var rateWidth = 0f
    private var infoWidth = 0f
    private var title: StaticLayout? = null
    private var titleRows = 0
    private var done = 0f
    /** The episode playing right now: has a coloured frame also without focus. */
    var current = false
        set(on) { if (field != on) { field = on; invalidate() } }

    init { isFocusable = frame; isClickable = frame }

    private fun text(size: Float, bold: Boolean) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, size, resources.displayMetrics)
        color = Color.WHITE
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    override fun show(b: Bitmap?) { if (picture !== b) { picture = b; layoutTitle(); invalidate() } }

    /** The big title is needed only without a picture, and its layout is the most expensive part of binding. */
    private fun layoutTitle() {
        val full = air?.title ?: item?.name.orEmpty()
        val rows = if (tag.isNotEmpty() && !poster) 2 else 3
        if (picture != null || title?.text?.toString() == full && titleRows == rows) return
        titleRows = rows
        title = StaticLayout.Builder.obtain(full, 0, full.length, large, (box.width() - 2 * if (poster) pad else dp(27f)).toInt())
            .setAlignment(Layout.Alignment.ALIGN_CENTER).setMaxLines(rows).setEllipsize(TextUtils.TruncateAt.END).build()
    }

    /** The picture this tile would show for [i]. */
    fun art(i: Item) = if (i.kind == Kind.LIVE) Images.Art(i.pictures(false), Images.Style.LOGO, (box.width() * 0.63f).toInt(), (box.height() * 0.48f).toInt())
        else Images.Art(i.pictures(!poster), if (poster) Images.Style.POSTER else Images.Style.WIDE, pictureW, pictureH)

    /** A broadcast from the TV guide: the title, and below it the channel and the hour. */
    fun bind(a: Airing) {
        val now = System.currentTimeMillis()
        val s = a.next(now) ?: a.showings.last()
        item = null; air = a
        tag = ""; tagWidth = 0f; rate = ""
        done = if (s.on(now)) (now - s.start).toFloat() / (s.stop - s.start) else 0f
        val room = box.width() - 2 * pad
        name = TextUtils.ellipsize(a.title, small, room, TextUtils.TruncateAt.END).toString()
        // The hour always stays whole; a long channel name gives way.
        val time = "  ·  ${Airings.time(s, now)}"
        info = TextUtils.ellipsize(s.channel, tiny, room - tiny.measureText(time), TextUtils.TruncateAt.END).toString() + time
        contentDescription = listOf(tr(R.string.in_guide), if (a.kind == Kind.MOVIE || a.kind == Kind.SERIES) KIND_LABEL[a.kind] else "", a.title, s.channel, Airings.time(s, now)).filter { it.isNotEmpty() }.joinToString(", ")
        app.images.art(this, Images.Art(pictures(a, wide = true), Images.Style.WIDE, pictureW, pictureH, s.logo))
        layoutTitle()
        invalidate()
    }

    /** [note] replaces the ordinary line of details. */
    fun bind(i: Item?, now: Programme? = null, note: String? = null) {
        item = i; air = null
        // Episodes have no type icon and no account mark: they all come from one account.
        tag = if (icon) app.tag(i) else ""
        tagWidth = if (tag.isEmpty()) 0f else mark.measureText(tag) + dp(9f)
        val live = i?.kind == Kind.LIVE
        val full = i?.name.orEmpty()
        val more = when {
            i == null -> ""
            live -> now?.let { "${it.title}  ·  ${hours(it)}" } ?: note ?: tr(R.string.guide_none)
            else -> note ?: meta(i)
        }
        done = if (i == null) 0f else if (live) now?.part(System.currentTimeMillis()) ?: 0f else if (i.pos > 0 && i.dur > 0) i.pos.toFloat() / i.dur else 0f
        val room = box.width() - 2 * if (poster) dp(2f) else pad
        name = TextUtils.ellipsize(full, small, room, TextUtils.TruncateAt.END).toString()
        // Hours only in full: cut in half they say nothing.
        val fits = if (live && now != null && tiny.measureText(more) > room) now.title else more
        info = TextUtils.ellipsize(fits, tiny, room, TextUtils.TruncateAt.END).toString()
        infoWidth = tiny.measureText(info)
        rate = if (poster && i != null && !live) rating(i) else ""
        rateWidth = if (rate.isEmpty()) 0f else tiny.measureText(rate)
        contentDescription = if (i == null) "…" else listOf(KIND_LABEL[i.kind], full, more, if (rate.isEmpty()) "" else tr(R.string.rating_n, rate), tag).filter { it.isNotEmpty() }.joinToString(", ")
        if (i == null) { app.images.forget(this); show(null) } else app.images.art(this, art(i))
        layoutTitle()
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val i = item
        val p = picture
        val a = air
        if (a != null) {
            if (p != null) c.drawBitmap(p, box.left, box.top, copy) else { fill.color = CARD; c.drawRoundRect(box, radius, radius, fill) }
            broadcast(c, a.kind)
            tiny.color = if (p != null) Color.WHITE else DIM
            val bottom = foot(c, if (p != null) name else "")
            if (p == null) title?.let { big(c, it, box.top + dp(24f), bottom) }
        }
        else if (i == null) { fill.color = CARD; c.drawRoundRect(box, radius, radius, fill) }
        else if (i.kind == Kind.LIVE || p == null) plain(c, i, p)
        else if (poster) {
            c.drawBitmap(p, box.left, box.top, copy)
            icon(c, i.kind)
            tag(c)
            bar(c, box.left + dp(4f), box.top + pictureH - dp(8f), box.right - dp(4f))
            tiny.color = DIM
            val y = box.top + pictureH + dp(3f) - small.fontMetrics(0)
            c.drawText(name, box.left + dp(2f), y, small)
            c.drawText(info, box.left + dp(2f), y + dp(14f), tiny)
            rate(c, dp(2f), y + dp(14f))
        } else {
            c.drawBitmap(p, box.left, box.top, copy)
            icon(c, i.kind)
            tag(c)
            tiny.color = Color.WHITE
            foot(c, name)
        }
        if (current) {
            line.strokeWidth = dp(3f); line.color = ACCENT
            part.set(box); part.inset(dp(1.5f), dp(1.5f))
            c.drawRoundRect(part, radius, radius, line)
        }
        if (isFocused || !frame && isSelected) {
            line.strokeWidth = dp(2f); line.color = BG
            part.set(box); part.inset(dp(0.5f), dp(0.5f))
            c.drawRoundRect(part, radius, radius, line)
            line.strokeWidth = dp(3f); line.color = -1
            part.set(box); part.inset(-dp(2.5f), -dp(2.5f))
            c.drawRoundRect(part, radius + dp(2f), radius + dp(2f), line)
        }
    }

    /** A dark field; a channel has its logo in the middle, and without a picture there is a big title in the middle. */
    private fun plain(c: Canvas, i: Item, logo: Bitmap?) {
        fill.color = CARD
        c.drawRoundRect(box, radius, radius, fill)
        icon(c, i.kind)
        tiny.color = DIM
        val bottom = foot(c, if (logo != null) name else "")
        // Without a picture the title starts below the account mark.
        val top = box.top + dp(if (logo == null && !poster && tag.isNotEmpty()) 26f else 3f)
        val middle = (top + bottom) / 2
        if (logo != null) c.drawBitmap(logo, box.centerX() - logo.width / 2f, maxOf(top, middle - logo.height / 2f), copy)
        else title?.let { big(c, it, top, bottom) }
        tag(c)
    }

    private fun big(c: Canvas, t: StaticLayout, top: Float, bottom: Float) {
        c.save()
        c.translate(box.centerX() - t.width / 2f, maxOf(top, (top + bottom) / 2 - t.height / 2f))
        t.draw(c)
        c.restore()
    }

    /** A calendar on a bright field says that this is a broadcast and not something from the playlist; next to it the kind, when it is known. */
    private fun broadcast(c: Canvas, kind: Int) {
        val x = box.left + dp(5f); val y = box.top + dp(5f)
        fill.color = ACCENT
        part.set(x, y, x + dp(20f), y + dp(20f)); c.drawRoundRect(part, dp(5f), dp(5f), fill)
        val d = calendar ?: context.getDrawable(R.drawable.ic_air)!!.mutate().also { calendar = it }
        d.setBounds((x + dp(3f)).toInt(), (y + dp(3f)).toInt(), (x + dp(17f)).toInt(), (y + dp(17f)).toInt())
        d.draw(c)
        if (kind == Kind.MOVIE || kind == Kind.SERIES) icon(c, kind, dp(23f))
    }
    private var calendar: Drawable? = null

    /** Text and the bar at the bottom edge; returns where they start. */
    private fun foot(c: Canvas, first: String): Float {
        var y = box.bottom - dp(6f)
        if (done > 0f) { y -= dp(4f); bar(c, box.left + pad, y, box.right - pad); y -= dp(2f) }
        if (info.isNotEmpty() || rate.isNotEmpty()) { c.drawText(info, box.left + pad, y - tiny.fontMetrics(1), tiny); rate(c, pad, y - tiny.fontMetrics(1)); y -= dp(14f) }
        if (first.isNotEmpty()) { c.drawText(first, box.left + pad, y - small.fontMetrics(1), small); y -= dp(15f) }
        return y
    }

    /** On the right of the line of details. A longer line wins, because it says more. */
    private fun rate(c: Canvas, side: Float, y: Float) {
        if (rate.isEmpty() || infoWidth + dp(5f) + rateWidth > box.width() - 2 * side) return
        val was = tiny.color
        tiny.color = TEXT
        c.drawText(rate, box.right - side - rateWidth, y, tiny)
        tiny.color = was
    }

    /** Progress on a dark track is visible on the tile and on every photo. */
    private fun bar(c: Canvas, left: Float, top: Float, right: Float) {
        if (done <= 0f) return
        val r = dp(2f)
        // A dark outline around it: on a white poster the bar alone would disappear.
        fill.color = 0xB3000000.toInt()
        part.set(left, top, right, top + dp(4f)); part.inset(-dp(1.5f), -dp(1.5f)); c.drawRoundRect(part, r * 1.7f, r * 1.7f, fill)
        fill.color = ACCENT
        part.set(left, top, right, top + dp(4f))
        part.right = left + maxOf(dp(4f), (right - left) * done.coerceAtMost(1f)); c.drawRoundRect(part, r, r, fill)
    }

    /** The account mark in the corner opposite the type icon. */
    private fun tag(c: Canvas) {
        if (tag.isEmpty()) return
        val right = box.right - dp(5f); val y = box.top + dp(5f)
        fill.color = 0xB30E1116.toInt()
        part.set(right - tagWidth, y, right, y + dp(20f)); c.drawRoundRect(part, dp(5f), dp(5f), fill)
        c.drawText(tag, right - tagWidth + dp(4.5f), y + dp(10f) - (mark.fontMetrics(0) + mark.fontMetrics(1)) / 2, mark)
    }

    private fun icon(c: Canvas, kind: Int, shift: Float = 0f) {
        if (!icon) return
        val x = box.left + dp(5f) + shift; val y = box.top + dp(5f)
        fill.color = 0xB30E1116.toInt()
        part.set(x, y, x + dp(20f), y + dp(20f)); c.drawRoundRect(part, dp(5f), dp(5f), fill)
        val d = icons[kind] ?: context.getDrawable(ICON[kind])!!.mutate().also { icons[kind] = it }
        d.setBounds((x + dp(3.5f)).toInt(), (y + dp(3.5f)).toInt(), (x + dp(16.5f)).toInt(), (y + dp(16.5f)).toInt())
        d.draw(c)
    }
    private val icons = arrayOfNulls<Drawable>(3)

    private val metrics = Paint.FontMetrics()
    /** 0: top edge of the letters, 1: bottom; without creating objects while drawing. */
    private fun TextPaint.fontMetrics(which: Int): Float { getFontMetrics(metrics); return if (which == 0) metrics.ascent else metrics.descent }

    override fun onFocusChanged(gain: Boolean, direction: Int, from: Rect?) { super.onFocusChanged(gain, direction, from); if (frame) grow(this, gain) }
    /** In a grid the grid itself has focus and the tile is only selected. */
    override fun setSelected(on: Boolean) { val was = isSelected; super.setSelected(on); if (!frame && was != on) { grow(this, on); invalidate() } }

    override fun onMeasure(w: Int, h: Int) = setMeasuredDimension(getDefaultSize((box.right + gap).toInt(), w), getDefaultSize((box.bottom + gap).toInt(), h))

    companion object {
        val ICON = intArrayOf(R.drawable.ic_tv, R.drawable.ic_film, R.drawable.ic_series)

        /** The selected tile is a little bigger and lies above its neighbours. */
        fun grow(v: View, on: Boolean) {
            v.translationZ = if (on) 1f else 0f
            v.animate().scaleX(if (on) 1.035f else 1f).scaleY(if (on) 1.035f else 1f).setDuration(110).start()
        }

        /** The picture from the guide, then from TMDB, which is asked only about what is certainly a film or a series. */
        fun pictures(a: Airing, wide: Boolean): List<String> {
            val tmdb = if (a.kind == Kind.MOVIE || a.kind == Kind.SERIES) "${if (wide) "tmdbw" else "tmdb"}:${a.kind}:0:${a.year}:${Airings.base(a.title, a.kind)}" else ""
            return listOf(a.icon, tmdb).filter { it.isNotEmpty() }
        }

        /** "7,8"; empty when the playlist gives none or something that is not on the scale to 10. */
        fun rating(i: Item) = if (i.rating >= 0.05f && i.rating <= 10f) "%.1f".format(Texts.locale, i.rating) else ""

        fun meta(i: Item) = listOf(if (i.year > 0) "${i.year}" else "", Quality.label(i.quality), if (i.fav) "★" else "")
            .filter { it.isNotEmpty() }.joinToString("  ·  ")

        /** Caption of an interrupted film, a series or a channel. */
        fun progress(i: Item): String {
            if (i.kind == Kind.LIVE) return tr(R.string.live)
            val left = if (i.dur > i.pos && i.pos > 0) Seek.left(i.dur - i.pos, inside = true) else ""
            if (i.kind == Kind.SERIES) return listOf(pl.szybkatv.core.EpisodeText.shown(i.episode), left).filter { it.isNotEmpty() }.joinToString("  ·  ").ifEmpty { tr(R.string.series_one) }
            return if (Seek.canResume(i.pos, i.dur)) tr(R.string.resume_from, Seek.time(i.pos)) else meta(i)
        }

        fun added(i: Item): String {
            val day = 24 * 3600_000L
            val zone = java.util.TimeZone.getDefault()
            fun date(t: Long) = (t + zone.getOffset(t)) / day
            val days = date(System.currentTimeMillis()) - date(i.added * 1000)
            val at = when { days <= 0L -> tr(R.string.today_low); days == 1L -> tr(R.string.yesterday_low); else -> tr(R.string.days_ago, days) }
            return if (i.newEpisodes) tr(R.string.new_episodes, at) else at
        }
    }
}
