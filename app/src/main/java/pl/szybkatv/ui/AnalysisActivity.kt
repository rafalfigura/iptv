package pl.szybkatv.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.TextView
import pl.szybkatv.data.Checkup
import pl.szybkatv.data.Errors
import pl.szybkatv.data.Halted
import pl.szybkatv.data.Monitor
import pl.szybkatv.R
import pl.szybkatv.tr

/** What was played lately, with every break and whose fault it was. OK shows the details. */
class AnalysisActivity : Activity() {
    private var all = emptyList<Monitor.Play>()
    private lateinit var check: TextView
    private lateinit var summary: TextView
    private lateinit var list: StableList
    private var checking = false
    private lateinit var chart: NetChart
    private var net: NetPanel? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        check = button(tr(R.string.check_now), ::checkNow)
        val clear = button(tr(R.string.clear)) {
            AlertDialog.Builder(this).setTitle(tr(R.string.ana_clear_ask)).setMessage(tr(R.string.ana_clear_note))
                .setPositiveButton(tr(R.string.clear)) { _, _ -> app.read { app.monitor.clear(); app.ui { check.requestFocus(); load() } } }.setNegativeButton(tr(R.string.cancel), null).show()
        }
        summary = label("", 15f, lines = 3)
        chart = NetChart(this)
        list = StableList(this).apply {
            adapter = Adapter
            setOnItemClickListener { _, _, pos, _ -> all[pos].let { Dialogs.long(this@AnalysisActivity, it.title, Monitor.whole(it)) } }
        }
        setContentView(column().apply {
            setBackgroundColor(BG)
            setPadding(dp(30), dp(18), dp(30), dp(12))
            addView(row().apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(label(tr(R.string.analysis), 18f, bold = true), params(0, WRAP, 1f))
                addView(button(tr(R.string.requests)) { net = NetPanel(this@AnalysisActivity).show() }, params(WRAP, WRAP, right = dp(6)))
                addView(check, params(WRAP, WRAP, right = dp(6)))
                addView(clear)
            })
            addView(summary, params(MATCH, WRAP, top = dp(8), left = dp(4)))
            addView(chart, params(MATCH, dp(220), top = dp(8), bottom = dp(8)))
            addView(label(tr(R.string.ana_hint), 13f, DIM, lines = 2), params(MATCH, WRAP, bottom = dp(4), left = dp(4)))
            addView(list, params(MATCH, 0, 1f))
        })
        check.requestFocus()
        load(first = true)
    }

    private fun load(first: Boolean = false) = app.read {
        val found = app.monitor.list()
        app.ui {
            if (isDestroyed) return@ui
            all = found
            Adapter.notifyDataSetChanged()
            summary.text = Monitor.summary(found)
            list.visible(found.isNotEmpty())
            if (first && found.isNotEmpty()) list.post { list.requestFocus() }
        }
    }

    private val again = object : Runnable { override fun run() { chart.show(app.meter.traffic.shot(), app.monitor.marks()); chart.postDelayed(this, 5_000) } }
    override fun onStart() { super.onStart(); again.run() }
    override fun onStop() { chart.removeCallbacks(again); super.onStop() }
    override fun onDestroy() { net?.close(); super.onDestroy() }

    private fun checkNow() {
        if (checking) return
        checking = true
        check.text = tr(R.string.checking)
        app.net {
            val text = try { Checkup.run(app, app.db.sources().filter { !app.settings.paused(it.id) }) } catch (e: Halted) { tr(R.string.ana_interrupted) }
            app.ui {
                checking = false
                if (isDestroyed) return@ui
                check.text = tr(R.string.check_now)
                Dialogs.long(this, tr(R.string.connection_state), text)
            }
        }
    }

    private val Adapter = object : BaseAdapter() {
        override fun getCount() = all.size
        override fun getItem(position: Int) = all[position]
        override fun getItemId(position: Int) = all[position].at
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: column().apply {
                setPadding(dp(14), dp(8), dp(14), dp(8))
                addView(row().apply { addView(label(size = 15f), params(0, WRAP, 1f)); addView(label(size = 12f, color = DIM)) })
                addView(label(size = 13f, color = DIM, lines = 2), params(MATCH, WRAP, top = dp(2)))
            }
            val p = all[position]
            val top = (v as ViewGroup).getChildAt(0) as ViewGroup
            (top.getChildAt(0) as TextView).text = p.title
            (top.getChildAt(1) as TextView).text = Errors.stamp(p.at)
            (v.getChildAt(1) as TextView).text = Monitor.line(p)
            return v
        }
    }
}
