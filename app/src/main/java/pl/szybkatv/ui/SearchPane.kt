package pl.szybkatv.ui

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import pl.szybkatv.core.Airing
import pl.szybkatv.core.Airings
import pl.szybkatv.core.Kind
import pl.szybkatv.core.People
import pl.szybkatv.core.Seek
import pl.szybkatv.data.Cast
import pl.szybkatv.data.Finder
import pl.szybkatv.data.Hit
import pl.szybkatv.data.Info
import pl.szybkatv.data.Item
import pl.szybkatv.data.Person
import pl.szybkatv.data.Programme
import pl.szybkatv.data.Query
import pl.szybkatv.data.Title
import pl.szybkatv.data.Vpn
import pl.szybkatv.R
import pl.szybkatv.tr

/** Results on the left, a preview of the selected one on the right. */
@SuppressLint("ViewConstructor")
class SearchPane(private val activity: Activity, private val setText: (Person) -> Unit, private val changed: () -> Unit) : LinearLayout(activity) {
    private val app = activity.app
    private val handler = Handler(Looper.getMainLooper())
    private var request = 0
    private var hits = emptyList<Hit>()
    private var items = emptyMap<Long, Item>()
    /** Broadcasts from the TV guide; those of an unknown kind wait under Films and Series until something tells what they are. */
    private var airs = emptyList<Airing>()
    private var type = Query.ANY
    private fun aired() = airs.filter { type == Query.ANY || type == Kind.LIVE || it.kind == type }
    private var shownAir: Airing? = null
    private var now = emptyMap<String, Programme>()
    private var shown: Item? = null

    private val side = context.dp(270)
    private val room = resources.displayMetrics.widthPixels - context.dp(26 + 30 + 12) - side
    val list = HitGrid(activity, room, { Play.click(activity, it, liveIds()) },
        { i -> Play.menu(activity, i, liveIds(), changed = ::updated) }, { Play.airing(activity, it) }, { Play.airing(activity, it, ask = true) }) { previewSoon(it) }
    private val empty = context.label("", 15f, DIM, lines = 3)
    private val cover = Cover(app, context, context.dp(84), context.dp(122))
    private val title = context.label(size = 17f, lines = 2, bold = true)
    private val meta = context.label(size = 12f, color = DIM, lines = 4)
    private val plot = context.label(size = 12f, color = 0xFFD3DAE5.toInt(), lines = 7)
    private val buttons = Flow(context)
    private val cast = PeopleRow(context, app, small = true) { setText(it) }
    private val castTitle = context.label(tr(R.string.cast), 12f, DIM).apply { visible(false) }
    private val panel: View

    // What stands in for things still loading: all results, more results, the whole preview, and the description with the cast.
    private val listGhost = Shimmer.results(context, room)
    private val moreGhost = Shimmer.strip(context)
    private val panelGhost = context.column(Shimmer.preview(context, app.tmdb.enabled)).apply { background = context.box(PANEL); setPadding(context.dp(14), context.dp(14), context.dp(10), context.dp(10)) }
    private val plotGhost = Shimmer.text(context, 4, plot.lineHeight)
    private val castGhost = Shimmer.people(context, small = true, photos = app.tmdb.enabled)

    init {
        setPadding(context.dp(26), context.dp(6), context.dp(30), 0)
        panel = context.column().apply {
            background = context.box(PANEL)
            setPadding(context.dp(14), context.dp(14), context.dp(10), context.dp(10))
            addView(context.row().apply {
                gravity = android.view.Gravity.TOP
                addView(cover, params(context.dp(84), context.dp(122), right = context.dp(12)))
                addView(context.column(title, meta), params(0, WRAP, 1f))
            })
            addView(buttons, params(MATCH, WRAP, top = context.dp(8)))
            addView(plot, params(MATCH, WRAP, top = context.dp(8)))
            addView(plotGhost, params(MATCH, WRAP, top = context.dp(8)))
            addView(castTitle, params(MATCH, WRAP, top = context.dp(8)))
            addView(cast, params(MATCH, WRAP))
            addView(castGhost, params(MATCH, WRAP))
            addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> fitPlot() }
        }
        addView(context.column().apply {
            addView(empty, params(MATCH, WRAP, left = context.dp(8), top = context.dp(10)))
            addView(FrameLayout(context).apply {
                addView(list, FrameLayout.LayoutParams(MATCH, MATCH))
                addView(listGhost, FrameLayout.LayoutParams(MATCH, MATCH))
                addView(moreGhost, FrameLayout.LayoutParams(MATCH, WRAP))
            }, params(MATCH, 0, 1f))
        }, params(0, MATCH, 1f, right = context.dp(12)))
        addView(panel, params(side, MATCH, bottom = context.dp(14)))
        addView(panelGhost, params(side, MATCH, bottom = context.dp(14)))
        waiting(false)
        look()
    }

    /** Parts of the current search that have not answered yet. Main thread only. */
    private var jobs = 0

    /** Results that are there stay; only empty places get shapes. */
    private fun look() {
        val none = hits.isEmpty() && aired().isEmpty()
        // The next results get their own preview and not the one of an earlier search.
        if (none) { shown = null; shownAir = null }
        val previewed = shown != null || shownAir != null
        listGhost.visible(none && jobs > 0)
        moreGhost.visible(!none && jobs > 0)
        panel.visible(!none && previewed)
        panelGhost.visible(if (none) jobs > 0 else !previewed)
    }

    /** One part of search [n] has ended. Results it has just passed on go through the search thread and the main thread twice, so this waits for them. */
    private fun done(n: Int) = app.search { app.ui { app.search { app.ui {
        if (n != request) return@ui
        if (--jobs == 0 && hits.isEmpty() && aired().isEmpty()) {
            empty.text = if (person == null) tr(R.string.search_nothing, last?.first.orEmpty()) else tr(R.string.person_nothing)
            empty.visible(true)
        }
        look()
    } } } }

    /** Whether the preview still waits for the description and the cast. */
    private fun waiting(on: Boolean) { plot.visible(!on); plotGhost.visible(on); castGhost.visible(on) }

    var above: () -> View? = { null }

    fun enter(): View? = if (hits.isEmpty() && aired().isEmpty()) null else list

    /** The list and the panel side by side: right always goes to the panel buttons, left back to the list. */
    override fun focusSearch(focused: View, direction: Int): View? {
        if (list.hasFocus()) return when (direction) {
            View.FOCUS_RIGHT -> buttons.getChildAt(0)?.takeIf { panel.visibility == VISIBLE } ?: focused
            View.FOCUS_UP -> above()
            else -> focused
        }
        val next = android.view.FocusFinder.getInstance().findNextFocus(panel as ViewGroup, focused, direction)
        return next ?: when (direction) { View.FOCUS_LEFT -> list; View.FOCUS_UP -> above(); else -> focused }
    }

    private fun liveIds() = hits.mapNotNull { items[it.id] }.filter { it.kind == Kind.LIVE }.map { it.id }

    /** After a menu or a panel button: the item in its new state, or null when its category has just been hidden. */
    private fun updated(new: Item?) {
        if (new != null) replace(new) else last?.let { (text, q) -> search(text, q, 0) }
        changed()
    }
    private var last: Pair<String, Query>? = null

    fun cancel() { request++; handler.removeCallbacksAndMessages(null) }

    /** First results from our own database; the internet adds its own later and delays nothing. */
    fun search(text: String, q: Query, wait: Long) {
        // A changed text is an ordinary search again, even if someone then types the same name.
        if (person?.name != text) person = null
        val who = person
        // A person from a button: their films and series together, whatever is selected on the bar. Typed text stays within the selected type.
        val qs = if (who == null) listOf(q) else listOf(q.with(Kind.MOVIE), q.with(Kind.SERIES))
        val n = ++request
        last = text to q
        type = if (who == null) q.kind else Query.ANY
        handler.removeCallbacksAndMessages(null)
        // The parts: our own database and, for a longer text, TMDB with titles, TMDB with the person, and Wikidata.
        val wide = text.trim().length >= 3
        jobs = 1 + if (wide) sources() else 0
        empty.visible(false)
        look()
        handler.postDelayed({
            app.search { try {
                if (n != request) return@search
                val t = SystemClock.elapsedRealtime()
                val typos = app.finder.ready
                val found = if (who == null) app.finder.find(text, q) else qs.flatMap { app.finder.more(text, it, who) }
                Log.i("SzybkaTV", "Szukanie: ${found.size} wyników w ${SystemClock.elapsedRealtime() - t} ms")
                publish(n, found, fresh = true) { if (who != null) empty.text = tr(R.string.person_searching); empty.visible(who != null && found.isEmpty()) }
                if (who != null) return@search
                // Right after the start or a refresh of a playlist the dictionary of typos may not be there yet; only a query with hardly any results needs it.
                if (!typos && found.count { !it.fuzzy } < Finder.ENOUGH) {
                    app.finder.prepare()
                    if (n != request) return@search
                    val more = app.finder.find(text, q)
                    if (more.map { it.id } != found.map { it.id }) publish(n, more) {}
                }
                val t2 = SystemClock.elapsedRealtime()
                val more = app.finder.more(text, q)
                Log.i("SzybkaTV", "Obsada: ${more.size} w ${SystemClock.elapsedRealtime() - t2} ms")
                add(n, more)
                if (n != request) return@search
                val t3 = SystemClock.elapsedRealtime()
                val aired = app.guide.search(text, q)
                Log.i("SzybkaTV", "Program TV w szukaniu: ${aired.size} w ${SystemClock.elapsedRealtime() - t3} ms")
                if (aired.isNotEmpty()) app.ui { if (n == request) showAirs(aired.map { a -> told?.takeIf { it.first == n }?.let { Airings.recognise(a, it.second) } ?: a }) }
            } finally { done(n) } }
        }, wait)
        if (wide) handler.postDelayed({ if (n == request) outside(n, text.trim(), qs, who) }, wait + if (who != null) 0 else 600)
    }

    /** A person chosen with a button; counts as long as their name is in the field. */
    var person: Person? = null
        set(v) { field = v; grab = v != null }
    /** The selection should move from the search field to the person's first title as soon as it appears. */
    private var grab = false

    /** How many times [outside] calls [done]. */
    private fun sources() = if (app.settings.wikidata) 3 else 2

    private fun outside(n: Int, text: String, q: List<Query>, who: Person?) = app.net { try {
        fun <T> quiet(empty: T, f: () -> T): T = try { f() } catch (e: Vpn.Blocked) { empty }
        val (titles, people) = if (who != null) Pair(emptyList(), listOf(who)) else quiet(Pair(emptyList(), emptyList())) { app.tmdb.search(text) }
        val first = people.firstOrNull()
        // Three sources run in parallel and each shows up as soon as it answers: the playlist is already there, then TMDB and Wikidata.
        val tmdb = java.util.concurrent.FutureTask { if (first == null || first.id == 0) null else quiet<Cast?>(null) { app.tmdb.person(first.id) } }
        app.net {
            tmdb.run()
            try { tmdb.get()?.let { found(n, it.titles, q) { _ -> tr(R.string.in_cast, it.name) } } } finally { done(n) }
        }
        if (app.settings.wikidata) app.net { try {
            val name = first?.name ?: text
            val w = quiet<Cast?>(null) { if (first == null && ' ' !in text) null else app.wikidata.person(name, first?.id ?: 0) } ?: return@net
            val t = try { tmdb.get(12, java.util.concurrent.TimeUnit.SECONDS) } catch (e: Exception) { null }
            // Without certainty that it is the same person, only TMDB stays.
            val sure = if (t != null) People.same(t.who, w.who) else if (first != null && first.id > 0) w.tmdb == first.id else People.fold(w.name) == People.fold(name)
            Log.i("SzybkaTV", "Filmografia: TMDB ${t?.titles?.size ?: 0}, Wikidata ${w.titles.size}, ta sama osoba: $sure")
            if (sure) found(n, w.titles, q) { _ -> tr(R.string.in_cast, t?.name ?: w.name) }
        } finally { done(n) } }
        val more = if (app.settings.wikidata && who == null) quiet(emptyList()) { app.wikidata.titles(text) } else emptyList()
        found(n, titles + more, q) { tr(R.string.title_matches, it.names.first()) }
        val works = (titles + more).filter { it.kind >= 0 }.map { Airings.Work(it.names, it.year, it.kind) }
        if (works.isNotEmpty()) app.ui { if (n == request) { told = n to works; showAirs(airs.map { Airings.recognise(it, works) }) } }
    } finally { done(n) } }

    /** Which of these titles are on the playlists. */
    private fun found(n: Int, titles: List<Title>, q: List<Query>, why: (Title) -> String) {
        if (titles.isEmpty() || n != request) return
        app.search {
            if (n != request) return@search
            val extra = LinkedHashMap<Long, Hit>()
            for (t in titles) for (one in q) for (id in app.finder.same(t, one)) if (id !in extra) extra[id] = Hit(id, why(t))
            add(n, extra.values.toList())
        }
    }

    /** Adds results to those already shown. Call on the search thread. */
    private fun add(n: Int, extra: List<Hit>) {
        if (extra.isNotEmpty()) app.ui {
            if (n != request) return@ui
            val before = hits
            app.search {
                val all = app.finder.join(before, extra)
                if (n == request && all.map { it.id } != before.map { it.id }) publish(n, all) { empty.visible(false) }
            }
        }
    }

    /** Titles from TMDB for the query of this number: they may tell what kind a broadcast is. */
    private var told: Pair<Int, List<Airings.Work>>? = null

    private fun showAirs(new: List<Airing>) {
        if (new.map { it.id to it.kind } == airs.map { it.id to it.kind }) return
        val keep = list.hasFocus()
        airs = new
        if (aired().isEmpty()) return
        fill(keep)
        empty.visible(false); look()
        previewSoon(list.current)
    }

    private fun publish(n: Int, found: List<Hit>, fresh: Boolean = false, then: () -> Unit) {
        val rows = app.db.itemsInOrder(found.map { it.id })
        val programmes = app.guide.now(rows.filter { it.kind == Kind.LIVE }.map { it.key })
        app.ui {
            if (n != request) return@ui
            val keep = list.hasFocus()
            hits = found
            if (fresh) airs = emptyList()
            items = rows.associateBy { it.id }
            now = programmes
            fill(keep)
            look()
            if (grab && hits.isNotEmpty()) { grab = false; if (activity.currentFocus is android.widget.EditText) list.requestFocus() }
            then()
            previewSoon(list.current)
        }
    }

    private fun fill(keep: Boolean) = list.show(hits.mapNotNull { items[it.id] }, now, ::note, keep, aired()) { i -> hits.any { it.id == i.id && it.fuzzy } }

    /** Under the title only what the tile does not show: the stopping point or the reason for the hit. The year and the rest are in the preview. */
    private fun note(i: Item) = if (Seek.canResume(i.pos, i.dur)) tr(R.string.resume_short, Seek.time(i.pos)) else why(i.id).ifEmpty { if (i.kind == Kind.LIVE) tr(R.string.guide_none) else "" }
    private fun why(id: Long) = hits.firstOrNull { it.id == id }?.why.orEmpty()

    private fun replace(i: Item) { items = items + (i.id to i); fill(true); if (shown?.id == i.id) preview(i, info) }

    // --- preview ---

    private fun previewSoon(id: Long) {
        handler.removeCallbacksAndMessages(PREVIEW)
        handler.postAtTime({
            items[id]?.let { if (it !== shown) preview(it, info.takeIf { _ -> shown?.id == id }) }
            airs.firstOrNull { it.id == id }?.let { if (it !== shownAir) preview(it) }
            look()
        }, PREVIEW, SystemClock.uptimeMillis() + 250)
    }

    private fun add(text: String, act: () -> Unit) = buttons.addView(context.button(text, act).apply { textSize = 12f; setPadding(dp(11), dp(8), dp(11), dp(8)) })
    private fun add(p: Pair<String, () -> Unit>) = add(p.first, p.second)

    /** New buttons in place of the old ones; the selection stays on the same one, also when its name has changed. */
    private fun refill(fill: () -> Unit) {
        val at = buttons.focusedChild?.let(buttons::indexOfChild) ?: -1
        // Otherwise the focus would escape to the bar at the top for a moment.
        if (at >= 0) { buttons.isFocusable = true; buttons.descendantFocusability = FOCUS_BEFORE_DESCENDANTS; buttons.requestFocus() }
        buttons.removeAllViews()
        fill()
        if (at >= 0) { buttons.descendantFocusability = FOCUS_AFTER_DESCENDANTS; buttons.getChildAt(at.coerceAtMost(buttons.childCount - 1))?.requestFocus(); buttons.isFocusable = false }
    }

    /** A broadcast: when and where, the description, and all the other hours and channels. */
    private fun preview(a: Airing) {
        shown = null; shownAir = a; info = null
        val now = System.currentTimeMillis()
        val s = a.next(now) ?: a.showings.last()
        cover.bind(a)
        title.text = a.title
        meta.text = listOf(Play.kindOf(a), if (a.year > 0) "${a.year}" else "", s.channel, Airings.time(s, now)).filter { it.isNotEmpty() }.joinToString("  ·  ")
        castTitle.visible(false); cast.show(emptyList())
        handler.removeCallbacksAndMessages(GHOST); waiting(false)
        refill {
            add(if (s.on(now)) tr(R.string.watch) else Play.TUNE) { Play.channel(activity, s) }
            add(Play.GUIDE) { GuideActivity.open(activity, s.item, s.start) }
        }
        app.search {
            if (shownAir !== a) return@search
            val have = Play.owned(app, a) ?: return@search
            app.ui { if (shownAir === a) add(Play.FROM_LIST) { Play.click(activity, have) } }
        }
        val rest = Play.others(a, s, now)
        plot.text = rest
        app.read {
            val text = app.guide.text(s)
            app.ui { if (shownAir === a) plot.text = listOf(rest, text).filter { it.isNotEmpty() }.joinToString("\n\n") }
        }
    }

    /** The description of [shown], once it is known. */
    private var info: Info? = null

    private fun preview(i: Item, given: Info?) {
        shown = i; shownAir = null; info = given
        cover.bind(i)
        title.text = i.name
        fill(i, given)
        // Stored descriptions come at once, and shapes flashing for a moment would only disturb.
        if (given == null && i.kind != Kind.LIVE) handler.postAtTime({ if (shown === i) waiting(true) }, GHOST, SystemClock.uptimeMillis() + 120)
        // The same things under the same names as in the menu of a held OK.
        refill {
            add(Play.startName(i)) { Play.click(activity, i, liveIds()) }
            if (i.kind == Kind.LIVE) { add(Play.GUIDE) { GuideActivity.open(activity, i.id) }; add(Play.DAY) { Play.schedule(activity, i, liveIds()) } }
            else add(Play.detailsName(i)) { Play.openDetails(activity, i) }
            add(Play.favourite(app, i, ::updated))
            if (i.kind != Kind.LIVE) add(Play.later(app, i, ::updated))
        }
        if (i.kind == Kind.LIVE) app.read {
            val day = app.guide.day(i.key, 7)
            app.ui { if (shown === i) plot.text = day.joinToString("\n") { "${hour(it.start)}  ${it.title}" }.ifEmpty { tr(R.string.guide_none) } }
        } else if (given == null) app.net {
            if (shown !== i) return@net
            var got: Info? = null
            try { got = app.infos.load(i) } finally { app.ui { if (shown === i) { info = got; fill(i, got) } } }
        }
    }

    private fun fill(i: Item, info: Info?) {
        handler.removeCallbacksAndMessages(GHOST)
        waiting(false)
        meta.text = listOf(KIND_LABEL[i.kind], app.tag(i), Tile.meta(i), i.region, info?.line.orEmpty(), why(i.id)).filter { it.isNotEmpty() }.joinToString("  ·  ")
        plot.text = info?.plot.orEmpty()
        val people = info?.people.orEmpty()
        cast.show(people)
        // Faces say by themselves what this row is, and the description needs the space.
        castTitle.visible(people.isNotEmpty() && !cast.photos)
        fitPlot()
    }

    /** With photos the description gets as many lines as fit above them. */
    private fun fitPlot() {
        val room = panel.height - panel.paddingBottom - plot.top - dp(12) - cast.tall
        val lines = if (cast.photos && panel.height > 0) (room / plot.lineHeight).coerceIn(2, 7) else 7
        if (plot.maxLines != lines) plot.post { plot.maxLines = lines }
    }

    private fun dp(v: Int) = context.dp(v)

    private companion object { val PREVIEW = Any(); val GHOST = Any() }
}
