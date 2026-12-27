package pl.szybkatv.ui

import android.app.Activity
import android.app.AlertDialog
import android.os.Bundle
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import pl.szybkatv.R
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Seek
import pl.szybkatv.data.Details
import pl.szybkatv.data.Episode
import pl.szybkatv.data.Info
import pl.szybkatv.data.Item
import pl.szybkatv.tr

/** Film: description and playback. Series: seasons and episodes. */
class DetailActivity : Activity() {
    private lateinit var poster: ImageView
    private lateinit var title: TextView
    private lateinit var meta: TextView
    private lateinit var plot: TextView
    private lateinit var message: TextView
    private lateinit var buttons: LinearLayout
    private lateinit var cast: PeopleRow
    private lateinit var seasons: SeasonsView
    private lateinit var head: LinearLayout
    private lateinit var plotGhost: FrameLayout
    private lateinit var castGhost: Shimmer
    private lateinit var seasonsGhost: Shimmer

    private var item: Item? = null
    private var details: Details? = null
    private var opened = false
    private var line = ""
    /** The version the episodes come from; another account when the first one does not answer. */
    private var from: Item? = null

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        poster = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; setBackgroundColor(CARD) }
        title = label(size = 26f, lines = 2, bold = true)
        meta = label(size = 15f, color = DIM, lines = 3)
        plot = label(size = 15f, color = 0xFFD3DAE5.toInt(), lines = 7)
        plot.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> plot.post(::showMore) }
        message = label("", 16f, DIM, lines = 3).apply { visible(false) }
        buttons = row()
        cast = PeopleRow(this, app, small = false) { p ->
            startActivity(android.content.Intent(this, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("person", p.name).putExtra("personId", p.id))
        }
        seasons = SeasonsView(this, ::playEpisode, ::episodeMenu).apply { above = { cast.enter() ?: firstButton() }; visible(false) }
        plotGhost = FrameLayout(this).apply { addView(Shimmer.text(context, 5, plot.lineHeight)); visible(false) }
        castGhost = Shimmer.people(this, small = false, photos = app.tmdb.enabled).apply { visible(false) }
        seasonsGhost = Shimmer.seasons(this, SeasonsView.tile(this)).apply { visible(false) }
        head = row().apply {
            gravity = android.view.Gravity.TOP
            setPadding(dp(36), dp(28), dp(36), 0)
            addView(poster, params(dp(200), dp(300), right = dp(28)))
            addView(column().apply {
                addView(title)
                addView(meta, params(MATCH, WRAP, top = dp(6)))
                addView(plot, params(MATCH, WRAP, top = dp(10)))
                addView(plotGhost, params(MATCH, WRAP, top = dp(10)))
                addView(buttons, params(MATCH, WRAP, top = dp(14)))
                addView(cast, params(MATCH, WRAP, top = dp(8)))
                addView(castGhost, params(MATCH, WRAP, top = dp(8)))
                addView(message, params(MATCH, WRAP, top = dp(8)))
            }, params(0, WRAP, 1f))
        }
        setContentView(column().apply {
            setBackgroundColor(BG)
            addView(head, params(MATCH, WRAP))
            addView(FrameLayout(context).apply {
                addView(seasons, FrameLayout.LayoutParams(MATCH, MATCH))
                addView(seasonsGhost, FrameLayout.LayoutParams(MATCH, MATCH))
            }, params(MATCH, 0, 1f, top = dp(6)))
        })
    }

    /** A series gives its space to seasons: a smaller poster and a shorter description. */
    private fun compact() {
        poster.layoutParams = params(dp(96), dp(144), right = dp(20))
        head.setPadding(dp(30), dp(18), dp(30), 0)
        title.maxLines = 1; meta.maxLines = 1; plot.maxLines = 2; plot.textSize = 13f
        plot.layoutParams = params(MATCH, WRAP, top = dp(4)); buttons.layoutParams = params(MATCH, WRAP, top = dp(6))
        plotGhost.removeAllViews(); plotGhost.addView(Shimmer.text(this, 2, plot.lineHeight)); plotGhost.layoutParams = params(MATCH, WRAP, top = dp(4))
        seasons.visible(true)
    }

    /** Whether the description with the cast has come, or certainly will not. */
    private var described = false
    /** The server is being asked. */
    private var asking = false

    /** Shapes in the place of what is still to come. */
    private fun look() {
        val text = asking && !described
        plot.visible(!text && plot.text.isNotEmpty())
        plotGhost.visible(text); castGhost.visible(text)
        seasonsGhost.visible(asking && item?.kind == Kind.SERIES && details?.episodes.isNullOrEmpty())
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN) seasons.held = event.repeatCount > 0
        return super.dispatchKeyEvent(event)
    }

    override fun onResume() {
        super.onResume()
        val id = intent.getLongExtra("id", 0)
        app.read {
            val i = app.db.item(id)
            app.ui {
                if (i == null) finish()
                else {
                    val first = item == null
                    show(i)
                    if (first || i.kind == Kind.SERIES) fetch(i)
                }
            }
        }
    }

    private fun show(i: Item) {
        if (item == null && i.kind == Kind.SERIES) compact()
        item = i
        title.text = i.name
        app.images.load(poster, i.cover, dp(200), dp(300), i.tmdb)
        meta.text = facts(i)
        val focused = buttons.indexOfChild(buttons.focusedChild)
        buttons.removeAllViews()
        fun add(text: String, act: () -> Unit) = buttons.addView(button(text, act), params(WRAP, WRAP, right = dp(8)))
        if (i.kind == Kind.MOVIE) {
            add(if (Seek.canResume(i.pos, i.dur)) tr(R.string.play_stopped_at, Seek.time(i.pos)) else tr(R.string.play_button)) { playMovie(i) }
        }
        else {
            add(tr(R.string.play_button)) { details?.episodes?.let(Play::next)?.let(::playEpisode) }
            buttons.getChildAt(0).tag = PLAY
            showPlay()
        }
        add(if (i.fav) tr(R.string.fav_on_button) else tr(R.string.fav_add_button)) {
            app.write {
                app.db.setFavourite(i.key, !i.fav)
                val new = app.db.item(i.id)
                app.ui { app.changed(); Play.said(app, !i.fav); if (new != null) show(new) }
            }
        }
        if (i.kind != Kind.LIVE) add(if (i.watch) tr(R.string.watch_on_button) else tr(R.string.watch_add_button)) {
            app.write {
                app.db.setWatch(i.key, !i.watch)
                val new = app.db.item(i.id)
                app.ui { app.changed(); Play.saidWatch(app, !i.watch); if (new != null) show(new) }
            }
        }
        add(tr(R.string.description)) { AlertDialog.Builder(this).setTitle(i.name).setMessage(plot.text).show() }
        buttons.getChildAt(buttons.childCount - 1).tag = MORE
        showMore()
        if (i.kind == Kind.MOVIE || focused >= 0) (buttons.getChildAt(focused)?.takeIf { it.isEnabled && it.visibility == android.view.View.VISIBLE } ?: firstButton())?.requestFocus()
    }

    private fun firstButton() = (0 until buttons.childCount).map(buttons::getChildAt).firstOrNull { it.isEnabled && it.visibility == android.view.View.VISIBLE }

    /** The series button: it waits for the episodes and says which one was interrupted. */
    private fun showPlay() {
        val b = buttons.findViewWithTag<TextView>(PLAY) ?: return
        val e = details?.episodes?.let(Play::next)
        b.text = if (e != null && Seek.canResume(e.pos, e.dur)) tr(R.string.resume_episode_button, e.season, e.number) else tr(R.string.play_button)
        b.isEnabled = e != null
        b.alpha = if (e != null) 1f else 0.45f
    }

    /** "Opis" is there only when the text does not fit. */
    private fun showMore() {
        val b = buttons.findViewWithTag<TextView>(MORE) ?: return
        val l = plot.layout
        val cut = plot.visibility == android.view.View.VISIBLE && l != null && l.lineCount > 0 && (l.lineCount > plot.maxLines || l.getEllipsisCount(l.lineCount - 1) > 0)
        if (!cut && b.isFocused) firstButton()?.requestFocus()
        b.visible(cut)
    }

    private fun about(i: Item) = listOf(app.tag(i), Tile.meta(i)).filter { it.isNotEmpty() }.joinToString("  ·  ")

    /** Only when episodes could not be fetched. */
    private fun retry(i: Item) {
        for (n in 0 until buttons.childCount) if (buttons.getChildAt(n).tag == RETRY) return
        buttons.addView(button(tr(R.string.try_again)) { message.visible(false); fetch(i) }.apply { tag = RETRY }, params(WRAP, WRAP, right = dp(8)))
        buttons.getChildAt(buttons.childCount - 1).requestFocus()
    }

    /** What is stored shows at once, and the server only corrects it. */
    private fun fetch(i: Item) {
        asking = true
        // Stored data comes at once, and shapes flashing for a moment would only disturb.
        head.postDelayed(::look, 120)
        app.soon { try { ask(i) } finally { app.ui { if (!isDestroyed) { asking = false; look() } } } }
    }

    private fun ask(i: Item) {
        val old = Play.saved(app, i)?.details?.takeIf { it.episodes.isNotEmpty() }
        val known = app.infos.saved(i.key)
        if (old != null || known != null) app.ui {
            if (isDestroyed) return@ui
            if (old != null) take(i, old)
            if (known != null) describe(i, known, old)
            if (old != null || i.kind == Kind.MOVIE) message.visible(false)
        }
        // The account server knows nothing more about a film than what is stored.
        if (i.kind == Kind.MOVIE && known != null) {
            val info = app.infos.load(i, asked = true) ?: return
            return app.ui { if (!isDestroyed) describe(i, info, null) }
        }
        val got = Play.fetch(app, i)
        val result = got.details
        // A description may wait; episodes should not.
        if (i.kind == Kind.SERIES && result != null) app.ui { if (!isDestroyed) take(got.show, result) }
        val info = app.infos.load(i, result.takeIf { got.why.isEmpty() && got.show.id == i.id }, asked = true)
        app.ui {
            if (isDestroyed) return@ui
            message.text = when {
                result == null && i.kind == Kind.SERIES && details == null -> tr(R.string.episodes_failed_why, got.why)
                result != null && i.kind == Kind.SERIES && got.why.isNotEmpty() -> got.why
                result != null && i.kind == Kind.SERIES && result.episodes.isEmpty() -> tr(R.string.episodes_none_yet)
                else -> ""
            }
            message.visible(message.text.isNotEmpty())
            if (result == null) { if (i.kind == Kind.SERIES && details == null) retry(i); return@ui }
            for (n in 0 until buttons.childCount) buttons.getChildAt(n)?.takeIf { it.tag == RETRY }?.let { b -> val had = b.isFocused; buttons.removeView(b); if (had) firstButton()?.requestFocus() }
            take(got.show, result)
            describe(i, info, result)
        }
    }

    /** The same episodes again change nothing: the viewer may already be choosing one. */
    private fun take(show: Item, d: Details) {
        from = show
        val new = d.episodes.map { listOf(it.key, it.url, it.title, it.pos, it.dur, it.seen, it.played, it.image, it.plot, it.line) }
        if (details != null && new == taken) return
        taken = new
        details = d
        if (d.episodes.isNotEmpty()) showSeasons(d.episodes)
        look()
    }
    private var taken: List<Any>? = null

    /** Description, cast and the line of details; [d] helps where [info] has nothing. */
    private fun describe(i: Item, info: Info?, d: Details?) {
        cast.show(info?.people.orEmpty())
        // Photos need room; the rest of the text is under "Opis".
        if (i.kind == Kind.MOVIE) plot.maxLines = if (cast.photos) 5 else 7
        val text = info?.plot.orEmpty().ifEmpty { d?.plot.orEmpty() }
        if ("${plot.text}" != text) plot.text = text
        described = true
        look()
        line = info?.line.orEmpty().ifEmpty { d?.info.orEmpty() }
        meta.text = facts(item ?: i)
    }

    private fun facts(i: Item) = listOf(about(i), line).filter { it.isNotEmpty() }.joinToString(if (i.kind == Kind.SERIES) "  ·  " else "\n")

    /** The first time it opens where the viewer finished. */
    private fun showSeasons(all: List<Episode>) {
        seasons.series = item
        seasons.show(all, if (opened) null else Play.next(all))
        opened = true
        showPlay()
    }

    private fun playMovie(i: Item) = app.read {
        val p = PlayQueue.of(app, i) ?: return@read
        app.ui { PlayQueue.vod(listOf(p), 0, ask = true); Play.open(this) }
    }

    /** Held OK on an episode: what it is about and where to start. The menu has already asked, so nothing asks again. */
    private fun episodeMenu(e: Episode) {
        val name = SeasonsView.asItem(e, item, 0, 0).name
        val resume = Seek.canResume(e.pos, e.dur)
        val number = (from ?: item)?.number ?: 0
        val ask = (e.plot.isEmpty() || e.line.isEmpty()) && number > 0 && app.tmdb.enabled
        // A playlist without an account knows nothing about its episodes.
        if (e.plot.isEmpty() && e.line.isEmpty() && !ask) {
            val options = arrayListOf<Pair<String, () -> Unit>>()
            if (resume) { options += tr(R.string.resume) to { playEpisode(e, ask = false) }; options += tr(R.string.from_start) to { playEpisode(e, ask = false, restart = true) } }
            else options += tr(R.string.play) to { playEpisode(e) }
            AlertDialog.Builder(this).setTitle(name).setItems(options.map { it.first }.toTypedArray()) { _, n -> options[n].second() }.show().ignoreHeldOk()
            return
        }
        fun text(line: String, plot: String) = listOf(line, plot).filter { it.isNotEmpty() }.joinToString("\n\n")
        val b = AlertDialog.Builder(this).setTitle(name).setMessage(text(e.line, e.plot.ifEmpty { if (ask) tr(R.string.description_loading) else tr(R.string.description_none) }))
        if (resume) b.setPositiveButton(tr(R.string.resume_from, Seek.time(e.pos))) { _, _ -> playEpisode(e, ask = false) }.setNegativeButton(tr(R.string.from_start)) { _, _ -> playEpisode(e, ask = false, restart = true) }
        else b.setPositiveButton(tr(R.string.play)) { _, _ -> playEpisode(e) }
        val d = b.show()
        d.ignoreHeldOk()
        // By itself the window selects the text, and OK would do nothing.
        d.getButton(AlertDialog.BUTTON_POSITIVE)?.run { post { requestFocus() } }
        if (!ask) return
        val count = SeasonsView.count(details?.episodes.orEmpty().filter { it.season == e.season })
        app.net {
            val more = try { app.tmdb.episode(number, e.season, e.number, count) } catch (x: java.io.IOException) { null }
            app.ui { if (d.isShowing) d.setMessage(text(e.line.ifEmpty { more?.second.orEmpty() }, e.plot.ifEmpty { more?.first.orEmpty() }.ifEmpty { tr(R.string.description_none) })) }
        }
    }

    private fun playEpisode(chosen: Episode) = playEpisode(chosen, ask = true)
    private fun playEpisode(chosen: Episode, ask: Boolean, restart: Boolean = false) {
        val show = from ?: item ?: return
        val all = details?.episodes ?: return
        PlayQueue.vod(Play.queue(show, all), (all.indexOf(chosen).takeIf { it >= 0 } ?: all.indexOfFirst { it.key == chosen.key }).coerceAtLeast(0), ask = ask, restart = restart)
        Play.open(this)
    }

    private companion object { const val RETRY = "retry"; const val PLAY = "play"; const val MORE = "more" }
}
