package pl.szybkatv.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.TextView
import pl.szybkatv.R
import pl.szybkatv.data.Errors
import pl.szybkatv.tr

/** What went wrong lately: a list with the newest at the top, OK shows technical details. */
class ErrorsActivity : Activity() {
    private var area: Errors.Area? = null
    private var all = emptyList<Errors.Entry>()
    private lateinit var filter: TextView
    private lateinit var clear: TextView
    private lateinit var empty: TextView
    private lateinit var list: StableList

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        filter = button(tr(R.string.area_all)) {
            val names = listOf(tr(R.string.all_low)) + Errors.Area.entries.map { it.label }
            Dialogs.pick(this, tr(R.string.area_ask), names.toTypedArray(), (area?.ordinal ?: -1) + 1) { area = Errors.Area.entries.getOrNull(it - 1); filter.text = tr(R.string.area_one, names[it]); load() }
        }
        clear = button(tr(R.string.history_clear)) {
            AlertDialog.Builder(this).setTitle(tr(R.string.errors_clear_ask)).setMessage(tr(R.string.errors_clear_note))
                .setPositiveButton(tr(R.string.clear)) { _, _ -> app.read { app.errors.clear(); app.ui { filter.requestFocus(); load() } } }.setNegativeButton(tr(R.string.cancel), null).show()
        }
        empty = label("", 15f, DIM, lines = 3)
        list = StableList(this).apply {
            adapter = Adapter
            setOnItemClickListener { _, _, pos, _ -> details(all[pos]) }
        }
        setContentView(column().apply {
            setBackgroundColor(BG)
            setPadding(dp(30), dp(18), dp(30), dp(12))
            addView(row().apply {
                gravity = android.view.Gravity.CENTER_VERTICAL
                addView(label(tr(R.string.error_history), 18f, bold = true), params(0, WRAP, 1f))
                addView(filter, params(WRAP, WRAP, right = dp(6)))
                addView(clear)
            })
            addView(label(tr(R.string.errors_hint, Errors.DAYS, Errors.MAX), 13f, DIM), params(MATCH, WRAP, top = dp(8), bottom = dp(6), left = dp(4)))
            addView(empty, params(MATCH, WRAP, top = dp(20), left = dp(4)))
            addView(list, params(MATCH, 0, 1f))
        })
        filter.requestFocus()
        load(first = true)
    }

    private fun load(first: Boolean = false) {
        val a = area
        app.read {
            val found = app.errors.list(a)
            app.ui {
                if (isDestroyed || a != area) return@ui
                all = found
                Adapter.notifyDataSetChanged()
                empty.text = if (found.isNotEmpty()) "" else if (a == null) tr(R.string.errors_none) else tr(R.string.errors_none_area)
                empty.visible(found.isEmpty()); list.visible(found.isNotEmpty())
                if (first && found.isNotEmpty()) list.post { list.requestFocus() }
            }
        }
    }

    private fun details(e: Errors.Entry) {
        Dialogs.long(this, e.text, listOf(e.area.label + if (e.about().isEmpty()) "" else "  ·  ${e.about()}",
            if (e.count > 1) tr(R.string.err_counts, e.count, Errors.stamp(e.first), Errors.stamp(e.last)) else Errors.stamp(e.last), e.more()).joinToString("\n\n"))
    }

    private val Adapter = object : BaseAdapter() {
        override fun getCount() = all.size
        override fun getItem(position: Int) = all[position]
        override fun getItemId(position: Int) = all[position].id
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: column().apply {
                setPadding(dp(14), dp(8), dp(14), dp(8))
                addView(row().apply { addView(label(size = 12f, color = DIM), params(0, WRAP, 1f)); addView(label(size = 12f, color = DIM)) })
                addView(label(size = 15f, lines = 2), params(MATCH, WRAP, top = dp(2)))
            }
            val e = all[position]
            val top = (v as ViewGroup).getChildAt(0) as ViewGroup
            (top.getChildAt(0) as TextView).text = listOf(e.area.label, e.about()).filter { it.isNotEmpty() }.joinToString("  ·  ")
            (top.getChildAt(1) as TextView).text = e.whenText()
            (v.getChildAt(1) as TextView).text = e.text + e.blamed().let { if (it.isEmpty()) "" else tr(R.string.err_blamed_line, it) }
            return v
        }
    }
}
