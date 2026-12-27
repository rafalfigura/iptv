package pl.szybkatv.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.text.TextPaint
import android.text.TextUtils
import android.util.LruCache
import android.view.KeyEvent
import android.view.View
import pl.szybkatv.R
import pl.szybkatv.core.Timeline
import pl.szybkatv.core.Timeline.Place
import pl.szybkatv.core.Timeline.Slot
import pl.szybkatv.data.Item
import pl.szybkatv.tr

/**
 * TV guide grid: channels in rows, time horizontally. One view draws only what is visible
 * and takes from the database only the visible rows with a small reserve.
 */
@SuppressLint("ViewConstructor")
class GuideView(activity: Activity, private val picked: (Item?, Slot?) -> Unit, private val open: (Item, Slot) -> Unit) : View(activity) {
    private class Line(val item: Item, val slots: List<Slot>)

    private val app = activity.app
    private val left = context.dp(158)
    private val head = context.dp(24)
    private val high = context.dp(46)
    private val gap = context.dp(2)
    private val pad = context.dp(7)
    private val logo = context.dp(28)
    private val lines = LruCache<Long, Line>(120)
    private var version = 0
    private var asked = -1

    var ids = LongArray(0)
        private set
    var row = 0
        private set
    private var top = 0
    private var from = 0L
    private var to = 0L
    var place = Place(0, 0)
        private set

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frame = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = context.dp(3).toFloat(); color = TEXT }
    private val picture = Paint(Paint.FILTER_BITMAP_FLAG)
    private fun pen(size: Float, tint: Int, bold: Boolean = false) = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size * resources.displayMetrics.scaledDensity; color = tint; isFakeBoldText = bold
    }
    private val title = pen(12f, TEXT)
    private val name = pen(11f, TEXT, true)
    private val small = pen(10f, DIM)
    private val box = RectF()
    private val bell = context.getDrawable(pl.szybkatv.R.drawable.ic_bell)!!.mutate().apply { setTint(WAIT) }

    init {
        isFocusable = true
        setBackgroundColor(BG)
        defaultFocusHighlightEnabled()
    }

    /** The grid draws the frame itself; the system highlight of the whole view would only get in the way. */
    private fun defaultFocusHighlightEnabled() { if (android.os.Build.VERSION.SDK_INT >= 26) defaultFocusHighlightEnabled = false }

    private val span get() = SPAN
    private val visibleRows get() = maxOf(1, (height - head) / high)
    private val nowView get() = Timeline.floor(System.currentTimeMillis()).coerceIn(from, maxOf(from, to - span))

    /** A new list of channels; [start] is the channel to select. With [keep] the current hour stays. */
    fun show(list: LongArray, start: Long, first: Long, last: Long, keep: Boolean) {
        ids = list; from = first; to = maxOf(last, first + span)
        version++; asked = -1; lines.evictAll()
        row = list.indexOf(start).coerceAtLeast(0)
        val now = System.currentTimeMillis()
        place = if (keep && place.view > 0) place.copy(view = place.view.coerceIn(from, to - span)) else Place(nowView, now)
        top = Timeline.top(maxOf(0, row - 1), row, visibleRows, ids.size)
        moved()
    }

    /** A jump to the moment [t] without changing the channel. */
    fun jump(t: Long) {
        val v = Timeline.floor(t).coerceIn(from, to - span)
        place = Place(v, t.coerceIn(v, v + span - 1))
        moved()
    }

    fun now() { place = Place(nowView, System.currentTimeMillis()); moved() }

    val isNow: Boolean get() {
        val now = System.currentTimeMillis()
        val s = slot() ?: return place.view == nowView
        return place.view == nowView && s.start <= now && s.end > now
    }

    private fun line(n: Int) = ids.getOrNull(n)?.let { lines.get(it) }
    private fun slot() = line(row)?.slots?.let { it[Timeline.index(it, place.at)] }

    private fun moved() {
        load()
        val l = line(row)
        picked(l?.item, slot())
        invalidate()
    }

    private fun load() {
        if (ids.isEmpty() || height == 0) return
        val n = visibleRows
        val missing = (top..minOf(top + n, ids.size - 1)).any { line(it) == null }
        if (!missing || asked == top) return
        asked = top
        val v = version; val at = top
        val part = (maxOf(0, top - n)..minOf(top + 2 * n, ids.size - 1)).map { ids[it] }.filter { lines.get(it) == null }
        app.read {
            // With a held arrow key only the last place counts.
            if (v != version || asked != at) return@read
            val items = app.db.items(part)
            val all = app.guide.range(items.map { it.key }, from, to)
            val done = items.map { Line(it, Timeline.slots(all[it.key].orEmpty(), from, to)) }
            app.ui { if (v == version) { done.forEach { lines.put(it.item.id, it) }; asked = -1; moved() } }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        top = Timeline.top(top, row, visibleRows, ids.size)
        post { moved() }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // A held arrow key speeds up after a while.
        val fast = event.repeatCount > 10
        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> return vertical(if (fast) -3 else -1)
            KeyEvent.KEYCODE_DPAD_DOWN -> return vertical(if (fast) 3 else 1)
            KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_CHANNEL_UP -> return vertical(-visibleRows + 1)
            KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_CHANNEL_DOWN -> return vertical(visibleRows - 1)
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val step = if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) 1 else -1
                val slots = line(row)?.slots ?: return true
                repeat(if (fast) 2 else 1) { place = Timeline.move(slots, place, step, span, from, to) }
                moved()
                return true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (event.repeatCount == 0) { event.startTracking(); held = false; removeCallbacks(holding); postDelayed(holding, android.view.ViewConfiguration.getLongPressTimeout().toLong()) }
                return true
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    /** Held OK: the menu of the channel; without a channel both are null. */
    var hold: (Item?, Slot?) -> Unit = { _, _ -> }

    private var held = false
    private val holding = Runnable { held = true; hold(line(row)?.item, slot()) }

    override fun onDetachedFromWindow() { removeCallbacks(holding); super.onDetachedFromWindow() }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_DPAD_CENTER && keyCode != KeyEvent.KEYCODE_ENTER && keyCode != KeyEvent.KEYCODE_NUMPAD_ENTER) return super.onKeyUp(keyCode, event)
        // Only a press started here: releasing OK from the previous screen starts nothing.
        removeCallbacks(holding)
        if (event.isTracking && !event.isCanceled && !held) line(row)?.let { l -> slot()?.let { open(l.item, it) } }
        return true
    }

    private fun vertical(step: Int): Boolean {
        // From the first row the up arrow goes out to the buttons.
        if (step < 0 && row == 0 || ids.isEmpty()) return false
        row = (row + step).coerceIn(0, ids.size - 1)
        top = Timeline.top(top, row, visibleRows, ids.size)
        place = Timeline.vertical(place, span)
        moved()
        return true
    }

    override fun onFocusChanged(gain: Boolean, direction: Int, from: Rect?) { super.onFocusChanged(gain, direction, from); if (!gain) removeCallbacks(holding); invalidate() }

    private fun x(t: Long) = left + (t - place.view).toFloat() / span * (width - left)

    override fun onDraw(c: Canvas) {
        super.onDraw(c)
        if (ids.isEmpty() || place.view == 0L) return
        val now = System.currentTimeMillis()
        var t = place.view
        while (t < place.view + span) { c.drawText(hour(t), x(t) + pad, head - pad.toFloat(), small); t += Timeline.HALF }
        c.save()
        c.clipRect(0, head, width, height)
        for (n in top..minOf(top + visibleRows, ids.size - 1)) drawRow(c, n, head + (n - top) * high, now)
        c.restore()
        if (now in place.view until place.view + span) {
            fill.color = BAD
            val at = x(now)
            c.drawRect(at - context.dp(1), (head - context.dp(5)).toFloat(), at + context.dp(1), height.toFloat(), fill)
        }
    }

    private fun drawRow(c: Canvas, n: Int, y: Int, now: Long) {
        val bottom = (y + high - gap).toFloat()
        fill.color = PANEL
        box.set(0f, y.toFloat(), (left - gap).toFloat(), bottom)
        c.drawRoundRect(box, pad.toFloat(), pad.toFloat(), fill)
        val middle = (y + bottom) / 2
        c.drawText("${n + 1}", pad.toFloat(), middle + small.textSize * 0.35f, small)
        val l = line(n) ?: return
        val pic = app.images.bitmap(l.item.cover, logo) { invalidate() }
        val px = context.dp(32).toFloat()
        if (pic != null) {
            val k = minOf(logo.toFloat() / pic.width, logo.toFloat() / pic.height)
            val w = pic.width * k / 2; val h = pic.height * k / 2
            box.set(px + logo / 2 - w, middle - h, px + logo / 2 + w, middle + h)
            c.drawBitmap(pic, null, box, picture)
        } else {
            // Without a logo: the first letter on a colour, as on tiles.
            fill.color = CARD
            box.set(px, middle - logo / 2, px + logo, middle + logo / 2)
            c.drawRoundRect(box, pad / 2f, pad / 2f, fill)
            val letter = l.item.name.take(1).uppercase()
            c.drawText(letter, px + (logo - name.measureText(letter)) / 2, middle + name.textSize * 0.35f, name)
        }
        val nx = px + logo + pad
        val tag = app.tag(l.item)
        c.drawText(short(l.item.name, name, left - gap - pad - nx), nx, if (tag.isEmpty()) middle + name.textSize * 0.35f else middle - context.dp(2), name)
        if (tag.isNotEmpty()) c.drawText(tag, nx, middle + small.textSize + context.dp(1), small)

        c.save()
        c.clipRect(left, y, width, y + high)
        val end = place.view + span
        val chosen = if (n == row) Timeline.index(l.slots, place.at) else -1
        var i = Timeline.index(l.slots, place.view)
        while (i < l.slots.size && l.slots[i].start < end) {
            val s = l.slots[i]
            val a = maxOf(x(s.start), left.toFloat()); val b = minOf(x(s.end), width.toFloat())
            val live = s.start <= now && s.end > now
            fill.color = when { s.programme == null -> PANEL; live -> ACTIVE; else -> CARD }
            box.set(a, y.toFloat(), maxOf(a + 1, b - gap), bottom)
            c.drawRoundRect(box, pad / 2f, pad / 2f, fill)
            val rings = s.programme != null && app.reminders.has(l.item.key, s.start)
            if (rings) { val k = context.dp(13); val r = (b - gap - pad).toInt(); if (r - k > a) { bell.setBounds(r - k, y + pad, r, y + pad + k); bell.draw(c) } }
            val room = b - a - 2 * pad - if (rings) context.dp(17) else 0
            if (room > pad * 5) {
                val p = s.programme
                if (p == null) c.drawText(short(tr(R.string.guide_none), small, room), a + pad, middle + small.textSize * 0.35f, small)
                else {
                    c.drawText(short(p.title, title, room), a + pad, middle - context.dp(2), title)
                    c.drawText(short(hours(p), small, room), a + pad, middle + small.textSize + context.dp(1), small)
                }
            }
            i++
        }
        if (chosen >= 0 && isFocused) {
            val s = l.slots[chosen]
            val d = frame.strokeWidth / 2
            // A very short programme gets a frame that can be seen from the sofa.
            val a = maxOf(x(s.start), left.toFloat())
            val b = maxOf(minOf(x(s.end), width.toFloat()) - gap, a + context.dp(14))
            box.set(a + d, y + d, b - d, bottom - d)
            c.drawRoundRect(box, pad / 2f, pad / 2f, frame)
        }
        c.restore()
    }

    private fun short(s: String, p: TextPaint, room: Float) = TextUtils.ellipsize(s, p, room, TextUtils.TruncateAt.END).toString()

    private companion object { const val SPAN = 2 * Timeline.HOUR }
}
