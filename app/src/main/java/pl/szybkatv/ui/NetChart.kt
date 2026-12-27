package pl.szybkatv.ui

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.TextView
import pl.szybkatv.core.Blame
import pl.szybkatv.core.Judge
import pl.szybkatv.core.Traffic
import pl.szybkatv.data.Errors
import pl.szybkatv.data.Monitor
import pl.szybkatv.R
import pl.szybkatv.tr

/** The last half an hour with the server: response times above, download speed below, on the same axis of time. Breaks go across both. */
class NetChart(context: Context) : View(context) {
    private var shot: Traffic.Shot? = null
    private var marks = emptyList<Monitor.Mark>()
    private val d = resources.displayMetrics.density
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 11 * resources.displayMetrics.scaledDensity }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 2 * d; strokeJoin = Paint.Join.ROUND }
    private val line = Path()
    private val area = Path()

    fun show(s: Traffic.Shot, m: List<Monitor.Mark>) { shot = s; marks = m; contentDescription = describe(s, m); invalidate() }

    override fun onDraw(c: Canvas) {
        val s = shot ?: return
        val left = 58 * d; val right = width - 12 * d
        if (s.empty) { ink.color = DIM; c.drawText(tr(R.string.net_nothing), 4 * d, height / 2f, ink); return }
        val text = ink.textSize
        val foot = height - text * 1.5f - 8 * d // the legend
        val base = foot - text * 1.6f // the bottom of the lower plot, above the hours
        val title = text + 7 * d
        val gap = text + 8 * d // the letters of breaks
        val each = (base - 2 * title - gap) / 2
        val top1 = title; val end1 = top1 + each
        val top2 = end1 + gap + title; val end2 = base
        fun x(t: Long) = left + (t - s.from).toFloat() / Traffic.SPAN * (right - left)

        for (m in marks) {
            val a = x(maxOf(m.at, s.from)); val b = maxOf(x(minOf(m.at + m.ms, s.now)), a + 3 * d)
            fill.color = color(m.blame) and 0xFFFFFF or 0x66000000
            c.drawRect(a, top1, b, end1, fill); c.drawRect(a, top2, b, end2, fill)
        }
        // Letters, because colours alone are not enough; not on top of each other.
        ink.color = TEXT; var taken = -1f
        for (m in marks.sortedBy { it.at }) { val a = x(maxOf(m.at, s.from)); if (a > taken) { val l = letter(m.blame); c.drawText(l, a, end1 + 1 + text, ink); taken = a + ink.measureText(l) + 3 * d } }

        val good = s.requests.filter { !it.bad && it.wait >= 0 && it.at >= s.from }
        val most = Traffic.top((good.maxOfOrNull { it.wait } ?: 0L).toDouble(), 200.0)
        axis(c, tr(R.string.net_answer_axis), left, right, top1, end1, "${most.toLong()}")
        fill.color = LINE
        for (r in good) c.drawCircle(x(r.at), end1 - (r.wait / most).toFloat() * each, 4 * d, fill)
        stroke.color = SERVER
        // A stream that broke later belongs to the moment it broke, not to its beginning.
        for (r in s.requests) { val t = if (r.wait >= 0 && r.error.isNotEmpty()) r.end else r.at; if (!r.bad || t < s.from) continue; val a = x(t); val y = top1 + 6 * d; val z = 4 * d; c.drawLine(a - z, y - z, a + z, y + z, stroke); c.drawLine(a - z, y + z, a + z, y - z, stroke) }

        val fast = Traffic.top(s.speed.maxOrNull() ?: 0.0, 5.0)
        axis(c, tr(R.string.net_speed_axis), left, right, top2, end2, "${fast.toLong()}")
        line.reset(); area.reset()
        val from = s.end - Traffic.COUNT * Traffic.STEP
        s.speed.forEachIndexed { i, v ->
            val a = x(from + i * Traffic.STEP + Traffic.STEP / 2).coerceIn(left, right); val y = end2 - (v / fast).toFloat() * each
            if (i == 0) { line.moveTo(a, y); area.moveTo(a, end2) } else line.lineTo(a, y)
            area.lineTo(a, y)
            if (i == s.speed.size - 1) area.lineTo(a, end2)
        }
        area.close()
        fill.color = LINE and 0xFFFFFF or 0x26000000; c.drawPath(area, fill)
        stroke.color = LINE; c.drawPath(line, stroke)

        ink.color = DIM
        for (n in 0..3) {
            val t = s.from + n * Traffic.SPAN / 3; val h = if (n == 3) tr(R.string.now_low) else hour(t); val w = ink.measureText(h)
            c.drawText(h, (x(t) - w / 2).coerceIn(left, right - w), base + text * 1.3f, ink)
        }
        var at = left; val y = height - 4 * d
        fun word(t: String) { ink.color = DIM; c.drawText(t, at, y, ink); at += ink.measureText(t) + 16 * d }
        fill.color = LINE; c.drawCircle(at + 4 * d, y - text * 0.35f, 4 * d, fill); at += 13 * d; word(tr(R.string.net_answer))
        val z = 4 * d; val m = y - text * 0.35f; stroke.color = SERVER
        c.drawLine(at, m - z, at + 2 * z, m + z, stroke); c.drawLine(at, m + z, at + 2 * z, m - z, stroke); at += 13 * d; word(tr(R.string.net_error))
        for ((b, t) in listOf(Blame.SERVER to tr(R.string.net_break_server), Blame.INTERNET to tr(R.string.net_break_internet), Blame.UNKNOWN to tr(R.string.net_break_other))) {
            fill.color = color(b); c.drawRect(at, y - text * 0.8f, at + 9 * d, y, fill); at += 14 * d; word(t)
        }
    }

    private fun axis(c: Canvas, title: String, left: Float, right: Float, top: Float, end: Float, most: String) {
        ink.color = TEXT; c.drawText(title, left, top - 6 * d, ink)
        fill.color = GRID; c.drawRect(left, top, right, top + 1, fill); c.drawRect(left, end, right, end + 1, fill)
        ink.color = DIM
        c.drawText(most, left - 6 * d - ink.measureText(most), top + ink.textSize * 0.8f, ink); c.drawText("0", left - 6 * d - ink.measureText("0"), end, ink)
    }

    companion object {
        private const val LINE = 0xFF4C8DF0.toInt()
        private const val SERVER = 0xFFE5484D.toInt()
        private const val INTERNET = 0xFFC98500.toInt()
        private const val OTHER = 0xFF8A94A6.toInt()
        private const val GRID = 0xFF3A4455.toInt()
        private fun color(b: Blame) = when (b) { Blame.SERVER -> SERVER; Blame.INTERNET -> INTERNET; else -> OTHER }
        private fun letter(b: Blame) = when (b) { Blame.SERVER -> "S"; Blame.INTERNET -> "I"; else -> "?" }

        /** The same in words. */
        fun describe(s: Traffic.Shot, m: List<Monitor.Mark>): String = if (s.empty) tr(R.string.net_nothing) else listOf(
            if (s.typical < 0) "" else tr(R.string.net_typical, s.typical), tr(R.string.net_speed, Judge.number(s.current)), tr(R.string.net_requests, s.requests.size, s.failed),
            if (m.isEmpty()) tr(R.string.mon_no_breaks) else tr(R.string.mon_breaks, Blame.count(m.map { it.blame }))).filter { it.isNotEmpty() }.joinToString("  ·  ")
    }
}

/** The chart with the list of requests under it; the same over a film and from settings. Up and down walk the list, OK shows the request and the response. */
class NetPanel(private val a: Activity) {
    private val summary = a.label("", 13f, lines = 2)
    private val chart = NetChart(a)
    private var all = emptyList<Traffic.Request>()
    private val list = StableList(a)
    private val adapter = object : BaseAdapter() {
        override fun getCount() = all.size
        override fun getItem(position: Int) = all[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, old: View?, parent: ViewGroup): View {
            val v = old ?: a.row().apply {
                setPadding(a.dp(12), a.dp(7), a.dp(12), a.dp(7))
                addView(a.label(size = 13f, color = DIM), params(a.dp(76), WRAP)); addView(a.label(size = 13f), params(0, WRAP, 1f)); addView(a.label(size = 13f), params(0, WRAP, 2f)); addView(a.label(size = 13f, color = DIM).apply { gravity = android.view.Gravity.END }, params(0, WRAP, 2f))
            }
            val r = all[position]
            listOf(Errors.stamp(r.at).substringAfter(' '), r.what, response(r), data(r)).forEachIndexed { i, t -> ((v as ViewGroup).getChildAt(i) as TextView).text = t }
            return v
        }
    }
    private val dialog = android.app.Dialog(a, android.R.style.Theme_DeviceDefault_NoActionBar)
    private val again = object : Runnable { override fun run() { load(); chart.postDelayed(this, 2_000) } }

    val open get() = dialog.isShowing

    fun show(): NetPanel {
        list.adapter = adapter
        list.setOnItemClickListener { _, _, n, _ -> details(all[n]) }
        dialog.setContentView(a.column().apply {
            background = a.box(PANEL, 9)
            setPadding(a.dp(18), a.dp(14), a.dp(18), a.dp(10))
            addView(a.label(tr(R.string.net_title), 16f, bold = true))
            addView(summary, params(MATCH, WRAP, top = a.dp(2), bottom = a.dp(6)))
            addView(chart, params(MATCH, a.dp(250)))
            addView(list, params(MATCH, 0, 1f, top = a.dp(6)))
        })
        dialog.window?.run {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(0))
            setLayout(a.resources.displayMetrics.widthPixels * 92 / 100, a.resources.displayMetrics.heightPixels * 94 / 100)
        }
        dialog.setOnDismissListener { chart.removeCallbacks(again) }
        dialog.show()
        load(); list.requestFocus(); chart.postDelayed(again, 2_000)
        return this
    }

    fun close() { if (dialog.isShowing) dialog.dismiss() }

    private fun load() {
        val s = a.app.meter.traffic.shot(); val m = a.app.monitor.marks()
        summary.text = NetChart.describe(s, m)
        chart.show(s, m)
        // New requests come at the top; somebody reading further down keeps the place.
        if (all.isEmpty() || list.selectedItemPosition <= 0) all = s.requests.asReversed()
        adapter.notifyDataSetChanged()
    }

    private fun details(r: Traffic.Request) {
        val text = tr(R.string.net_request, r.asked) + listOf(if (r.answer.isNotEmpty()) r.answer else if (r.end == 0L) tr(R.string.net_not_yet) else tr(R.string.did_not_come), response(r), data(r), r.steps, if (r.error.isEmpty()) "" else tr(R.string.err_error, r.error), r.why).filter { it.isNotEmpty() }.joinToString("\n")
        a.app.errors.clean(text) { if (!a.isFinishing && dialog.isShowing) Dialogs.long(a, "${Errors.stamp(r.at)}  ${r.what}", it) }
    }

    companion object {
        fun response(r: Traffic.Request) = when {
            r.wait >= 0 -> tr(R.string.net_code, r.code, r.wait) + if (r.error.isEmpty()) "" else tr(R.string.net_then_cut)
            r.error.isNotEmpty() -> tr(R.string.net_no_response)
            r.stopped -> tr(R.string.net_stopped)
            else -> tr(R.string.net_waiting)
        }
        fun data(r: Traffic.Request) = if (r.wait < 0) "" else tr(R.string.net_size_in, Traffic.size(r.bytes), Judge.time((if (r.end > 0) r.end else System.currentTimeMillis()) - r.at)) + if (r.end == 0L) tr(R.string.net_going) else ""
    }
}
