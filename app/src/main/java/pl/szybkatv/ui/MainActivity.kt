package pl.szybkatv.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import pl.szybkatv.core.Kind
import pl.szybkatv.core.TypeKey
import pl.szybkatv.data.Home
import pl.szybkatv.data.Item
import pl.szybkatv.data.Query
import pl.szybkatv.data.Shelf
import pl.szybkatv.R
import pl.szybkatv.tr

/** Home screen: the top bar, and below it rows or search results. */
class MainActivity : Activity() {
    private val handler = Handler(Looper.getMainLooper())
    private lateinit var bar: TopBar
    private lateinit var menu: SideMenu
    private lateinit var warning: Strip
    private lateinit var status: TextView
    private lateinit var empty: TextView
    /** Leads to the accounts when there is nothing to show without them. */
    private lateinit var blank: View
    private lateinit var rows: RowsView
    private lateinit var results: SearchPane
    private var seenVersion = -1
    private var request = 0
    private var started = 0L
    private var shownType = -9
    private var lastTop: View? = null
    /** When the type was last changed. */
    private var typeChanged: Long? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        started = SystemClock.elapsedRealtime()
        val hint = label("", 11f, bold = true).apply { setPadding(dp(8), dp(2), dp(8), dp(2)); background = box(0xFF35507C.toInt(), 5); visible(false) }
        bar = TopBar(this, hint, { menu.open(rows.topRow) }, ::chooseType, { Status.openVpn(this) }, ::openAccounts, { Install.start(this) }) { startActivity(Intent(this, SettingsActivity::class.java)) }
        menu = SideMenu(this, hint, ::chooseType, ::goToRow) { bar.menu.requestFocus() }
        warning = Strip(this).apply {
            gravity = android.view.Gravity.CENTER_VERTICAL
            setBackgroundColor(0xFF3A1D22.toInt())
            setPadding(dp(30), dp(2), dp(26), dp(2))
            addView(label("", 14f), params(0, WRAP, 1f))
            addView(button(tr(R.string.open_surfshark)) { Status.openVpn(this@MainActivity) }.apply { textSize = 13f })
            visible(false)
        }
        status = label("", 13f, ACCENT).apply { setPadding(dp(30), dp(4), dp(30), 0); visible(false) }
        empty = label("", 17f, DIM, lines = 0).apply { gravity = android.view.Gravity.CENTER; setPadding(dp(80), 0, dp(80), 0); visible(false) }
        blank = button(tr(R.string.open_settings)) { openAccounts() }.apply { visible(false) }
        rows = RowsView(this, RowActions(::open, ::hold, ::random, ::holdRow,
            { r -> startActivity(Intent(this, GridActivity::class.java).putExtra("kind", r.category?.kind ?: app.settings.type)
                .putExtra("category", r.category?.id ?: when (r.id) { "recent" -> Query.RECENT; "fav" -> Query.FAVOURITES; "watch" -> Query.WATCH; else -> Query.ADDED }).putExtra("title", r.category?.name ?: if (r.id == "watch") tr(R.string.watchlist) else r.title)) },
            { startActivity(Intent(this, CategoriesActivity::class.java)) }, { GuideActivity.open(this) }))
        results = SearchPane(this, ::showPerson) { seenVersion = -1 }.apply { visible(false) }
        bar.search.run {
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
                override fun afterTextChanged(s: Editable?) = typed(120)
            })
            setOnEditorActionListener { v, _, _ ->
                (getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(v.windowToken, 0)
                if (searching) results.list.requestFocus()
                true
            }
        }
        // Vertical order: the top bar, the Surfshark strip, rows or results.
        val band = { if (warning.isShown) warning.getChildAt(1) else null }
        val content = { if (searching) results.enter() else rows.enterFirst() }
        val top = { lastTop?.takeIf { it.isShown } ?: bar.types.selected }
        bar.below = { band() ?: content() }
        warning.above = top
        warning.below = content
        // From the rows always to the selected type, so that the way to categories, search and settings is the same every time.
        rows.above = { band() ?: bar.types.selected }
        results.above = { band() ?: top() }
        bar.viewTreeObserver.addOnGlobalFocusChangeListener { _, new -> if (new != null && bar.contains(new)) lastTop = new }
        setContentView(FrameLayout(this).apply {
            setBackgroundColor(BG)
            addView(column().apply {
                addView(bar, params(MATCH, WRAP, left = dp(26), top = dp(17), right = dp(26), bottom = dp(4)))
                addView(warning, params(MATCH, WRAP))
                addView(status, params(MATCH, WRAP))
                addView(FrameLayout(context).apply {
                    addView(rows, FrameLayout.LayoutParams(MATCH, MATCH))
                    addView(empty, FrameLayout.LayoutParams(MATCH, MATCH))
                    addView(blank, FrameLayout.LayoutParams(WRAP, WRAP, android.view.Gravity.CENTER).apply { topMargin = dp(70) })
                    addView(results, FrameLayout.LayoutParams(MATCH, MATCH))
                }, params(MATCH, 0, 1f))
            })
            addView(menu, FrameLayout.LayoutParams(MATCH, MATCH))
            addView(hint, FrameLayout.LayoutParams(WRAP, WRAP))
        })
        app.importAccountFile()
        person(intent)
    }

    /** Everything on the playlists that this person plays in. */
    private fun showPerson(p: pl.szybkatv.data.Person) {
        menu.close()
        results.person = p
        bar.search.setText(p.name)
        results.list.requestFocus()
    }

    override fun onNewIntent(i: Intent) { super.onNewIntent(i); person(i) }
    private fun person(i: Intent) {
        val id = i.getLongExtra(pl.szybkatv.Launcher.OPEN, -1)
        if (id >= 0) { i.removeExtra(pl.szybkatv.Launcher.OPEN); fromLauncher(id, i.getBooleanExtra(pl.szybkatv.Launcher.RESUME, false)) }
        i.getStringExtra("person")?.let { name -> i.removeExtra("person"); rows.post { showPerson(pl.szybkatv.data.Person(i.getIntExtra("personId", 0), name)) } }
    }

    /** A tile from the TV home screen: a channel plays, a film and a series show details, and from "Continue watching" ([resume]) they play at once. */
    private fun fromLauncher(id: Long, resume: Boolean) = app.read {
        // The launcher may still show an item of an account that has just been switched off.
        val item = app.db.awake(longArrayOf(id)).firstOrNull()?.let(app.db::item) ?: return@read
        app.ui {
            if (isDestroyed) return@ui
            if (item.kind == Kind.LIVE || resume) Play.click(this, item, ask = false) else startActivity(Intent(this, DetailActivity::class.java).putExtra("id", id))
        }
    }

    private fun View.contains(v: View): Boolean { var p: Any? = v; while (p is View) { if (p === this) return true; p = p.parent }; return false }

    private val searching get() = bar.search.text.isNotBlank()

    override fun onResume() {
        super.onResume()
        app.onStatus = { text, finished ->
            showStatus(text)
            handler.removeCallbacks(hideStatus)
            // An import result disappears by itself; lasting trouble is shown by the IPTV dot.
            if (finished) { if (seenVersion != app.dataVersion) reload(keep = true); handler.postDelayed(hideStatus, 8_000) }
        }
        app.onLink = ::showLink
        app.onUpdate = ::showUpdate
        showUpdate(); Install.resumed(this)
        app.onDropped = { if (seenVersion != app.dataVersion) reload(keep = true) }
        showLink()
        showStatus(if (app.isImporting) app.status else "")
        checkLoop.run()
        handler.postDelayed(minute, 60_000)
        if (seenVersion != app.dataVersion) { reload(keep = true); if (searching) typed(0) }
    }

    override fun onPause() {
        app.onStatus = null
        app.onLink = null
        app.onUpdate = null
        app.onDropped = null
        handler.removeCallbacks(checkLoop); handler.removeCallbacks(minute)
        super.onPause()
    }

    override fun onDestroy() {
        results.cancel()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    private val checkLoop = object : Runnable { override fun run() { app.checkHealth(); if (app.vpn.connected) app.refreshStale(); app.updater.auto(); handler.postDelayed(this, if (app.trouble == null) 5 * 60_000L else 60_000L) } }
    private val hideStatus = Runnable { if (!app.isImporting) showStatus("") }
    private val minute = object : Runnable { override fun run() { rows.tick(); handler.postDelayed(this, 60_000) } }

    private fun showStatus(text: String) { status.text = text; status.visible(text.isNotEmpty()) }

    /** The status line belongs to the installation. */
    private var installing = false

    private fun showUpdate() {
        val u = app.updater
        val on = u.step == pl.szybkatv.data.Updater.Step.READY
        if (!on && bar.update.isFocused) bar.types.selected?.requestFocus()
        bar.update.visible(on)
        if (u.step == pl.szybkatv.data.Updater.Step.INSTALLING) { installing = true; showStatus(u.saying) } else if (installing) { installing = false; showStatus("") }
    }

    /** The state of every account with its description; the check runs again at once. */
    private fun openAccounts() {
        app.checkHealth()
        app.settings.section = 0
        startActivity(Intent(this, SettingsActivity::class.java))
    }

    private fun showLink() {
        val vpn = Status.vpn(app)
        val ok = app.vpn.connected
        val wait = app.vpn.state == pl.szybkatv.data.Vpn.State.CHECKING
        bar.vpn.show(if (vpn.isEmpty()) GOOD else if (ok || wait) WAIT else BAD, vpn, Status.place(app))
        val iptv = Status.iptv(app)
        if (iptv.isEmpty() && bar.iptv.isFocused) bar.types.selected.requestFocus()
        if (iptv.isNotEmpty()) bar.iptv.show(if (app.trouble?.partial == true) WAIT else BAD, iptv)
        bar.iptv.visible(iptv.isNotEmpty())
        val off = !ok && !wait
        if (off) (warning.getChildAt(0) as TextView).text = when (app.vpn.state) {
            pl.szybkatv.data.Vpn.State.DISCONNECTED -> tr(R.string.paused_disconnected)
            else -> tr(R.string.paused_other, vpn)
        }
        if (!off && warning.hasFocus()) rows.focusFirst()
        warning.visible(off)
    }

    // --- rows ---

    private fun chooseType(k: Int) {
        // OK on an already selected type has nothing to change, so it opens its categories.
        if (k == app.settings.type) return startActivity(Intent(this, CategoriesActivity::class.java))
        app.settings.type = k
        typeChanged = SystemClock.uptimeMillis()
        results.person = null
        rows.drop()
        reload(keep = false)
        if (searching) typed(0)
    }

    /** From the side menu: the chosen row at the top of the home screen, also when the menu was opened over search results. */
    private fun goToRow(id: String) {
        if (bar.search.text.isNotEmpty()) bar.search.setText("")
        rows.jump(id)
    }

    private fun reload(keep: Boolean, light: Boolean = false) {
        seenVersion = app.dataVersion
        val q = Home.query(app.settings)
        val same = keep && shownType == q.kind
        shownType = q.kind
        bar.types.select(q.kind); menu.types.select(q.kind)
        val n = ++request
        handler.removeCallbacksAndMessages(SETTLE)
        val ready = if (same) null else app.shelf.get(q, app.dataVersion)
        if (ready == null) return app.read { if (n == request) { val r = ready(q); app.ui { if (n == request && !isDestroyed) show(r, same, light) } } }
        show(ready, keep = false, light = false)
        // It was read some time ago: programmes and marks may have changed since then. After a few quick changes only the last one checks that.
        handler.postAtTime({
            app.read {
                if (n != request) return@read
                val r = ready(q)
                val equal = r.home.sign == ready.home.sign
                app.ui { if (n == request && !isDestroyed) { if (equal) app.shelf.put(r) else show(r, keep = true, light = true) } }
            }
        }, SETTLE, SystemClock.uptimeMillis() + 400)
    }

    /** Reads the whole home screen of the type in [q]. Off the main thread. */
    private fun ready(q: Query): Shelf.Ready {
        val version = app.dataVersion
        val home = Home.load(app.db, app.guide, app.settings, q)
        val all = app.db.sources()
        return Shelf.Ready(home, q, if (all.isEmpty()) 0 else if (all.all { app.settings.paused(it.id) }) -1 else all.size, version)
    }

    /** The other types get ready in the background, with the pictures of their first tiles. */
    private fun preload(q: Query) {
        for (k in listOf(Kind.MOVIE, Kind.SERIES, Kind.LIVE, Query.ANY)) if (k != q.kind) app.ahead {
            val other = Home.query(app.settings).with(k)
            if (isDestroyed || app.playing || app.shelf.get(other, app.dataVersion) != null) return@ahead
            val r = ready(other)
            app.shelf.put(r)
            app.ui { if (!isDestroyed && r.version == app.dataVersion) rows.preload(list(r.home, other)) }
        }
    }

    /** Rows of the home screen, without empty ones. */
    private fun list(h: Home, q: Query): ArrayList<Row> {
        val ids = HashSet<String>()
        val list = ArrayList<Row>()
        val pins = app.settings.rowPins(q.kind)
        if (h.rows.any { it.category != null }) for (e in h.rows) {
            val c = e.category
            // The same category from two playlists has one key, but these are two rows.
            var id = if (c == null) e.key else "cat${e.key}"
            while (!ids.add(id)) id += "+"
            if (c != null) { list += Row(id, "${e.name} (${c.count})", if (c.kind == Kind.LIVE) Look.CHANNEL else Look.POSTER, c, h.tops[c.id]?.items, key = e.key, name = e.name).apply { h.tops[c.id]?.let { now = it.now } }; continue }
            when (e.key) {
                "recent" -> if (h.recent.isNotEmpty()) list += Row(id, e.name, Look.RECENT, items = h.recent, notes = h.recent.map(Tile::progress), key = e.key).apply { now = h.now }
                "fav" -> if (h.favourites.isNotEmpty()) list += Row(id, e.name, Look.RECENT, items = h.favourites, notes = h.favourites.map(Tile::progress), key = e.key).apply { now = h.now }
                "watch" -> if (h.watch.isNotEmpty()) list += Row(id, "${e.name} (${e.count})", Look.RECENT, items = h.watch, notes = h.watch.map(Tile::progress), key = e.key, name = e.name)
                Row.TODAY -> list += Row(id, e.name, Look.TODAY, items = h.today, notes = h.today.map { listOf(if (it.kind == Kind.MOVIE) tr(R.string.movie_for_today) else tr(R.string.series_for_today), Tile.meta(it)).filter { t -> t.isNotEmpty() }.joinToString("  ·  ") }, key = e.key)
                "added" -> if (h.added.isNotEmpty()) list += Row(id, e.name, Look.POSTER, items = h.added, notes = h.added.map(Tile::added), key = e.key)
            }
        }
        if (q.kind == Kind.LIVE) list.firstOrNull { it.look == Look.CHANNEL }?.lead = 1
        for (r in list) r.pinned = r.key in pins
        return list
    }

    private fun show(r: Shelf.Ready, keep: Boolean, light: Boolean) {
        val h = r.home; val q = r.q; val sources = r.sources
        app.shelf.put(r)
        val any = h.rows.any { it.category != null }
        val list = list(h, q)
        menu.show(list.toList(), q.kind)
        list += Row("end", "", null)
        val first = started > 0
        rows.show(list, q, keep, light)
        if (any) preload(q)
        empty.visible(!any)
        blank.visible(!any && sources <= 0)
        if (blank.isShown && (currentFocus == null || rows.hasFocus())) blank.requestFocus()
        empty.text = when {
            app.isImporting -> tr(R.string.list_loading)
            sources == 0 -> tr(R.string.add_account_hint)
            sources < 0 -> tr(R.string.all_accounts_off)
            !app.vpn.connected -> tr(R.string.list_after_vpn)
            q.regions.isNotEmpty() || q.minQuality > 0 -> tr(R.string.nothing_fits)
            else -> tr(R.string.list_empty)
        }
        if (first) {
            val from = started; started = 0
            rows.post {
                if (currentFocus == null || currentFocus === bar.search) rows.focusFirst()
                rows.post { Log.i("SzybkaTV", "Start widoczny po ${SystemClock.elapsedRealtime() - from} ms"); reportFullyDrawn() }
            }
            app.ahead { app.finder.prepare() }
            app.read { Log.i("SzybkaTV", "Ulubione w bazie: ${app.db.favourites()}, na ekranie: ${h.favourites.size}") }
        }
    }

    // --- actions ---

    private fun open(i: Item, r: Row) = Play.click(this, i, lives(r))
    private fun lives(r: Row) = r.items.orEmpty().filter { it.kind == Kind.LIVE }.map { it.id }

    private fun hold(i: Item, r: Row) {
        val more = if (r.id != Row.TODAY) emptyList() else listOf(tr(R.string.draw_other) to {
            val q = Home.query(app.settings)
            app.read { Home.today(app.db, app.settings, q, i.kind, redraw = true); app.ui { reload(keep = true) } }
            Unit
        })
        Play.menu(this, i, lives(r), more, favourites = r.id == "fav", watch = r.id == "watch", forgotten = if (r.id == "recent") ({ reload(keep = true) }) else null,
            end = OrderActivity.options(this, r.key) { reload(keep = true) }) { if (it != null) rows.replace(it); reload(keep = true, light = it != null) }
    }

    /** The last tile held: only the row menu. */
    private fun holdRow(r: Row) {
        val options = OrderActivity.options(this, r.key) { reload(keep = true) }
        android.app.AlertDialog.Builder(this).setTitle(r.title).setItems(options.map { it.first }.toTypedArray()) { _, n -> options[n].second() }.show().ignoreHeldOk()
    }

    /** Picks at random within the selected type; with "Everything" it first picks a type, otherwise channels alone would win. */
    private fun random() {
        val q = Home.query(app.settings)
        app.read {
            fun pool(k: Int) = if (k == Kind.LIVE) app.db.ids(q.with(k)) else app.db.unwatched(k, q)
            val ids = (if (q.kind == Query.ANY) listOf(Kind.LIVE, Kind.MOVIE, Kind.SERIES).shuffled() else listOf(q.kind))
                .firstNotNullOfOrNull { k -> pool(k).takeIf { it.isNotEmpty() }?.let { k to it } }
            app.ui { if (!isFinishing) Play.random(this, ids?.second ?: LongArray(0), if (ids?.first == Kind.LIVE) ids.second else LongArray(0)) }
        }
    }

    // --- searching ---

    private fun typed(wait: Long) {
        val on = searching
        rows.visible(!on)
        results.visible(on)
        if (on) { empty.visible(false); blank.visible(false); results.search(bar.search.text.toString(), Home.query(app.settings), wait) }
        else { results.cancel(); if (seenVersion != app.dataVersion) reload(keep = true) }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            menu.isOpen -> menu.close()
            bar.search.text.isNotEmpty() -> { bar.search.setText(""); rows.post { rows.requestFocus() } }
            rows.rowToStart() -> Unit
            !rows.isTop -> rows.toTop()
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            rows.held = event.repeatCount > 0
            // A double or held OK while changing the type does not open categories.
            if (event.keyCode in OK_KEYS && (currentFocus === bar.types.selected || currentFocus === menu.types.selected) && TypeKey.ignore(event.repeatCount, event.eventTime, typeChanged)) return true
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode == KeyEvent.KEYCODE_SEARCH) { menu.close(); bar.search.requestFocus(); return true }
        if (keyCode == KeyEvent.KEYCODE_GUIDE) { GuideActivity.open(this); return true }
        if (keyCode == KeyEvent.KEYCODE_MENU) { startActivity(Intent(this, SettingsActivity::class.java)); return true }
        return super.onKeyDown(keyCode, event)
    }
}

/** The check of a home screen that was shown from memory. */
private val SETTLE = Any()
private val OK_KEYS = intArrayOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER)
