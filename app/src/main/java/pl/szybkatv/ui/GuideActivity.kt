package pl.szybkatv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import pl.szybkatv.R
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Timeline
import pl.szybkatv.data.Category
import pl.szybkatv.data.Home
import pl.szybkatv.data.Item
import pl.szybkatv.data.Query
import pl.szybkatv.tr

/** TV guide of all channels. */
class GuideActivity : Activity() {
    private lateinit var view: GuideView
    private val title by lazy { label("", 18f, bold = true) }
    private val line by lazy { label("", 12f, ACCENT) }
    private val text by lazy { label("", 12f, DIM, lines = 2) }
    private lateinit var today: android.widget.Button
    private lateinit var tomorrow: android.widget.Button
    private lateinit var group: android.widget.Button
    private val empty by lazy { label("", 16f, DIM, lines = 3).apply { gravity = android.view.Gravity.CENTER } }
    private val handler = Handler(Looper.getMainLooper())
    private var category = Query.ALL
    private var groups = emptyList<Category>()
    private var seen = -1
    private var until = 0L

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        view = GuideView(this, ::describe) { item, s ->
            val now = System.currentTimeMillis()
            if (s.start <= now && s.end > now) Play.click(this, item, view.ids.asList())
            else if (s.programme != null) Play.programme(this, item, s.programme, view.ids.asList(), view::invalidate)
        }
        view.hold = ::menu
        today = button(tr(R.string.today)) { view.now(); view.requestFocus() }
        tomorrow = button(tr(R.string.tomorrow)) { view.jump(Timeline.day(System.currentTimeMillis(), 1, 6)); view.requestFocus() }
        group = button(tr(R.string.category_all)) { choose() }
        setContentView(column().apply {
            setBackgroundColor(BG)
            setPadding(dp(26), dp(14), dp(26), 0)
            addView(row().apply {
                addView(column().apply { addView(title); addView(line); addView(text, params(MATCH, dp(34))) }, params(0, WRAP, 1f, right = dp(16)))
                addView(today, params(WRAP, WRAP, right = dp(6))); addView(tomorrow, params(WRAP, WRAP, right = dp(6))); addView(group)
            }, params(MATCH, WRAP, bottom = dp(4)))
            addView(empty, params(MATCH, WRAP, top = dp(80)))
            addView(view, params(MATCH, 0, 1f))
        })
        view.requestFocus()
    }

    private val tick = object : Runnable { override fun run() { view.invalidate(); handler.postDelayed(this, 30_000) } }
    override fun onResume() { super.onResume(); if (seen != app.dataVersion) load(keep = seen >= 0); tick.run() }
    override fun onPause() { handler.removeCallbacks(tick); super.onPause() }

    /** Held OK. The category stays at the top, because it used to be the only thing here; without a channel there is nothing else to choose. */
    private fun menu(item: Item?, s: Timeline.Slot?) {
        if (item == null) return choose()
        val live = view.ids.asList()
        val more = arrayListOf<Pair<String, () -> Unit>>(tr(R.string.category_change) to ::choose)
        s?.programme?.let { p -> more += tr(R.string.programme_about) to { Play.programme(this, item, p, live, view::invalidate) }
            if (p.start > System.currentTimeMillis()) more += Play.reminder(this, item.key, item.name, p.title, p.start, p.end, view::invalidate)
        }
        Play.menu(this, item, live, more, guide = false) { new ->
            app.changed()
            // The channels here are exactly those of the category that has just been hidden.
            if (new == null && category >= 0) { category = Query.ALL; group.text = tr(R.string.category_all) }
            if (new == null || category == Query.FAVOURITES && !new.fav) load(keep = true, stay = true) else seen = app.dataVersion
        }
    }

    /** With [stay], when the selected channel has gone from the list, the selection moves to its neighbour. */
    private fun load(keep: Boolean, stay: Boolean = false) {
        val now = System.currentTimeMillis()
        val old = view.ids.getOrNull(view.row)
        val at = view.row
        seen = app.dataVersion
        val q = Home.query(app.settings)
        val ask = { c: Long -> Query(Kind.LIVE, c, q.regions, q.minQuality, q.sort, q.adult) }
        app.read {
            groups = app.db.categories(ask(Query.ALL))
            val all = app.db.ids(ask(category))
            val have = app.guide.have()
            // Channels without a guide at the end, the order in both parts unchanged.
            val ids = (all.filter { it in have } + all.filter { it !in have }).toLongArray()
            val start = old?.let { if (stay && it !in ids) ids.getOrNull(at.coerceAtMost(ids.size - 1)) ?: it else it } ?: intent.getLongExtra("id", -1).takeIf { it >= 0 }?.let { id -> if (id in ids) id else app.db.versions(id).firstOrNull { it in ids } } ?: app.db.ids(ask(Query.RECENT), 100).firstOrNull { it in ids } ?: -1
            until = app.guide.until()
            android.util.Log.i("SzybkaTV", "Program TV: ${ids.size} kanałów, ${all.count { it in have }} z programem, ${(until - now) / 3600_000} h naprzód, ${System.currentTimeMillis() - now} ms")
            app.db.ids(Query(Kind.LIVE, category, setOf("PL"), 0, Query.SORT_LIST, q.adult)).let { pl -> android.util.Log.i("SzybkaTV", "Program TV, polskie: ${pl.size}, z programem ${pl.count { it in have }}") }
            app.ui {
                if (isDestroyed) return@ui
                empty.text = if (ids.isEmpty()) tr(R.string.channels_none) else ""
                empty.visible(ids.isEmpty()); view.visible(ids.isNotEmpty())
                tomorrow.visible(until > Timeline.day(now, 1, 6))
                view.show(ids, start, Timeline.floor(now) - 2 * Timeline.HOUR, minOf(Timeline.ceil(until), Timeline.day(now, 8, 0)), keep)
                // Opened from a search result: straight to that broadcast.
                intent.getLongExtra("at", 0).takeIf { it > now && !keep }?.let(view::jump)
                if (ids.isEmpty()) group.requestFocus() else if (!keep) view.requestFocus()
            }
        }
    }

    private fun describe(item: Item?, s: Timeline.Slot?) {
        val p = s?.programme
        title.text = p?.title ?: if (item == null) "" else tr(R.string.guide_none)
        line.text = if (item == null) "" else listOf(if (p != null) "${day(p.start)}, ${hours(p)}" else "", item.name).filter { it.isNotEmpty() }.joinToString("  ·  ")
        text.text = p?.text.orEmpty()
        val place = view.place.view
        val next = place >= Timeline.day(System.currentTimeMillis(), 1, 0)
        today.isActivated = !next; tomorrow.isActivated = next && place < Timeline.day(System.currentTimeMillis(), 2, 0)
    }

    private fun day(t: Long) = pl.szybkatv.core.Airings.day(t, System.currentTimeMillis()).replaceFirstChar { it.uppercase() }

    private fun choose() {
        val names = listOf(tr(R.string.all_cap), tr(R.string.favourites)) + groups.map { "${it.name}  (${it.count})" }
        val keys = listOf(Query.ALL, Query.FAVOURITES) + groups.map { it.id }
        AlertDialog.Builder(this).setTitle(tr(R.string.category_channels))
            .setSingleChoiceItems(names.toTypedArray(), keys.indexOf(category)) { d, n ->
                d.dismiss()
                category = keys[n]
                group.text = tr(R.string.category_one, if (n == 0) tr(R.string.all_low) else if (n == 1) tr(R.string.favourites_low) else groups[n - 2].name)
                load(keep = true)
                view.requestFocus()
            }.show().ignoreHeldOk()
    }

    /** First back to now, then exit. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (view.ids.isEmpty() || view.isNow) @Suppress("DEPRECATION") super.onBackPressed()
        else { view.now(); view.requestFocus() }
    }

    companion object {
        fun open(a: Activity, id: Long = -1, /** The moment to show; 0 is now. */ at: Long = 0) = a.startActivity(Intent(a, GuideActivity::class.java).putExtra("id", id).putExtra("at", at))
    }
}
