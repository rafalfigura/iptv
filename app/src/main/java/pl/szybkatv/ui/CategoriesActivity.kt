package pl.szybkatv.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.TextView
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Names
import pl.szybkatv.data.Category
import pl.szybkatv.data.Home
import pl.szybkatv.data.Query
import pl.szybkatv.R
import pl.szybkatv.tr

/** All categories: OK opens, a held OK hides or restores. */
class CategoriesActivity : Activity() {
    private var kind = Kind.LIVE
    private var all = emptyList<Pair<Category, Boolean>>()
    private var rows = emptyList<Pair<Category, Boolean>>()
    private lateinit var tabs: List<View>
    private lateinit var search: EditText
    private lateinit var list: StableList

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        kind = app.settings.type.let { if (it == Query.ANY) Kind.LIVE else it }
        tabs = listOf("TV", tr(R.string.movies), tr(R.string.series_many)).mapIndexed { k, t -> button(t) { kind = k; load() } }
        search = EditText(this).apply {
            hint = tr(R.string.cat_search)
            setHintTextColor(DIM); setTextColor(TEXT); textSize = 14f; isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            background = tileBox(CARD); setPadding(dp(14), dp(10), dp(14), dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: Editable?) = filter()
            })
        }
        list = StableList(this).apply {
            adapter = Adapter
            setOnItemClickListener { _, _, pos, _ ->
                val (c, hidden) = rows[pos]
                if (hidden) toggle(listOf(c), false)
                else startActivity(Intent(context, GridActivity::class.java).putExtra("kind", c.kind).putExtra("category", c.id).putExtra("title", c.name))
            }
            setOnItemLongClickListener { _, _, pos, _ -> val (c, hidden) = rows[pos]; toggle(listOf(c), !hidden); true }
        }
        setContentView(column().apply {
            setBackgroundColor(BG)
            setPadding(dp(30), dp(18), dp(30), dp(12))
            addView(row().apply {
                tabs.forEach { addView(it, params(WRAP, WRAP, right = dp(6))) }
                addView(search, params(0, WRAP, 1f, right = dp(6)))
                addView(button(tr(R.string.arrange_rows)) { OrderActivity.open(this@CategoriesActivity, kind) }, params(WRAP, WRAP, right = dp(6)))
                addView(button(tr(R.string.hide_all)) { toggle(rows.map { it.first }, true) }, params(WRAP, WRAP, right = dp(6)))
                addView(button(tr(R.string.show_all)) { toggle(rows.map { it.first }, false) })
            })
            addView(label(tr(R.string.cat_hint), 13f, DIM), params(MATCH, WRAP, top = dp(8), bottom = dp(6), left = dp(4)))
            addView(list, params(MATCH, 0, 1f))
        })
        load(first = true)
    }

    private var seen = -1
    override fun onResume() { super.onResume(); if (seen >= 0 && seen != app.dataVersion) load() }
    override fun onPause() { seen = app.dataVersion; super.onPause() }

    /** The first time the selection goes to the first category; a list that is still empty would not take it. */
    private fun load(first: Boolean = false) {
        tabs.forEachIndexed { k, v -> v.isActivated = k == kind }
        val k = kind
        app.read {
            // The number must be the same as the one seen after opening the category.
            val shown = app.db.categories(Home.query(app.settings).with(k), hidden = true).associate { it.id to it.count }
            val found = app.db.allCategories(k).map { (c, h) -> Category(c.id, c.name, shown[c.id] ?: 0, c.kind) to h }
            app.ui { if (k == kind) { all = found; filter(); if (first) list.post { list.requestFocus() } } } }
    }

    private fun filter() {
        val q = Names.norm(search.text.toString())
        rows = if (q.isEmpty()) all else all.filter { q in Names.norm(it.first.name) }
        Adapter.notifyDataSetChanged()
    }

    private fun toggle(c: List<Category>, hidden: Boolean) = app.write { app.db.setHidden(c.map { it.id }, hidden); app.ui { app.changed(); load() } }

    private val Adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = rows[position].first.id
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val v = convertView ?: row().apply {
                setPadding(dp(14), dp(9), dp(14), dp(9))
                addView(label(size = 16f), params(0, WRAP, 1f)); addView(label(size = 13f, color = DIM))
            }
            val (c, hidden) = rows[position]
            ((v as ViewGroup).getChildAt(0) as TextView).run { text = "${c.name} (${c.count})"; setTextColor(if (hidden) 0xFF7D8798.toInt() else TEXT) }
            (v.getChildAt(1) as TextView).text = if (hidden) tr(R.string.hidden_category) else ""
            return v
        }
    }
}
