package pl.szybkatv.ui

import android.app.Activity
import android.os.Bundle
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Seek
import pl.szybkatv.data.Details
import pl.szybkatv.data.Episode
import pl.szybkatv.data.Item

/** Film: description and playback. Series: seasons and episodes. */
class DetailActivity : Activity() {
    private lateinit var poster: ImageView
    private lateinit var title: TextView
    private lateinit var meta: TextView
    private lateinit var plot: TextView
    private lateinit var message: TextView
    private lateinit var buttons: LinearLayout
    private lateinit var cast: LinearLayout
    private lateinit var seasons: SeasonsView
    private lateinit var head: LinearLayout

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
        message = label("Wczytuję…", 16f, DIM, lines = 3)
        buttons = row()
        cast = row()
        seasons = SeasonsView(this, ::playEpisode).apply { above = { buttons.focusedChild ?: buttons.getChildAt(0) }; visible(false) }
        head = row().apply {
            gravity = android.view.Gravity.TOP
            setPadding(dp(36), dp(28), dp(36), 0)
            addView(poster, params(dp(200), dp(300), right = dp(28)))
            addView(column().apply {
                addView(title)
                addView(meta, params(MATCH, WRAP, top = dp(6)))
                addView(plot, params(MATCH, WRAP, top = dp(10)))
                addView(buttons, params(MATCH, WRAP, top = dp(14)))
                addView(HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled = false; isFocusable = false; addView(cast) }, params(MATCH, WRAP, top = dp(8)))
                addView(message, params(MATCH, WRAP, top = dp(8)))
            }, params(0, WRAP, 1f))
        }
        setContentView(column().apply {
            setBackgroundColor(BG)
            addView(head, params(MATCH, WRAP))
            addView(seasons, params(MATCH, 0, 1f, top = dp(6)))
        })
    }

    /** A series gives its space to seasons: a smaller poster and a shorter description. */
    private fun compact() {
        poster.layoutParams = params(dp(96), dp(144), right = dp(20))
        head.setPadding(dp(30), dp(18), dp(30), 0)
        title.maxLines = 1; meta.maxLines = 1; plot.maxLines = 2; plot.textSize = 13f
        plot.layoutParams = params(MATCH, WRAP, top = dp(4)); buttons.layoutParams = params(MATCH, WRAP, top = dp(6))
        seasons.visible(true)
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
        meta.text = listOf(about(i), line).filter { it.isNotEmpty() }.joinToString("\n")
        val focused = buttons.indexOfChild(buttons.focusedChild)
        buttons.removeAllViews()
        fun add(text: String, act: () -> Unit) = buttons.addView(button(text, act), params(WRAP, WRAP, right = dp(8)))
        if (i.kind == Kind.MOVIE) {
            add(if (Seek.canResume(i.pos, i.dur)) "▶ Odtwórz (przerwane na ${Seek.time(i.pos)})" else "▶ Odtwórz") { playMovie(i) }
        }
        add(if (i.fav) "★ W ulubionych" else "☆ Do ulubionych") {
            app.write {
                app.db.setFavourite(i.key, !i.fav)
                val new = app.db.item(i.id)
                app.ui { app.changed(); Play.said(app, !i.fav); if (new != null) show(new) }
            }
        }
        if (i.kind != Kind.LIVE) add(if (i.watch) "✓ Do obejrzenia" else "+ Do obejrzenia") {
            app.write {
                app.db.setWatch(i.key, !i.watch)
                val new = app.db.item(i.id)
                app.ui { app.changed(); Play.saidWatch(app, !i.watch); if (new != null) show(new) }
            }
        }
        if (i.kind == Kind.MOVIE || focused >= 0) buttons.getChildAt(focused.coerceIn(0, buttons.childCount - 1)).requestFocus()
    }

    private fun about(i: Item) = listOf(app.tag(i), Tile.meta(i)).filter { it.isNotEmpty() }.joinToString("  ·  ")

    /** Only when episodes could not be fetched. */
    private fun retry(i: Item) {
        for (n in 0 until buttons.childCount) if (buttons.getChildAt(n).tag == RETRY) return
        buttons.addView(button("Spróbuj ponownie") { message.text = "Wczytuję…"; message.visible(true); fetch(i) }.apply { tag = RETRY }, params(WRAP, WRAP, right = dp(8)))
        buttons.getChildAt(buttons.childCount - 1).requestFocus()
    }

    private fun fetch(i: Item): Unit = app.soon {
        val got = Play.fetch(app, i)
        val result = got.details
        // A description may wait; episodes should not.
        if (i.kind == Kind.SERIES && result != null) app.ui { if (!isDestroyed) { from = got.show; details = result; if (result.episodes.isNotEmpty()) showSeasons(result.episodes) } }
        val info = app.infos.load(i, result.takeIf { got.why.isEmpty() && got.show.id == i.id }, asked = true)
        app.ui {
            if (isDestroyed) return@ui
            message.text = when {
                result == null && i.kind == Kind.SERIES && details == null -> "Nie udało się pobrać odcinków. ${got.why}"
                result != null && i.kind == Kind.SERIES && got.why.isNotEmpty() -> got.why
                result != null && i.kind == Kind.SERIES && result.episodes.isEmpty() -> "Ten serial nie ma jeszcze odcinków na liście."
                else -> ""
            }
            message.visible(message.text.isNotEmpty())
            if (result == null) { if (i.kind == Kind.SERIES && details == null) retry(i); return@ui }
            for (n in 0 until buttons.childCount) buttons.getChildAt(n)?.takeIf { it.tag == RETRY }?.let { b -> val had = b.isFocused; buttons.removeView(b); if (had) buttons.getChildAt(0)?.requestFocus() }
            from = got.show
            details = result
            cast.removeAllViews()
            for (p in info?.people.orEmpty()) cast.addView(button(p.name) {
                startActivity(android.content.Intent(this, MainActivity::class.java).addFlags(android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra("person", p.name).putExtra("personId", p.id))
            }.apply { textSize = 13f }, params(WRAP, WRAP, right = dp(6)))
            val text = info?.plot.orEmpty().ifEmpty { result.plot }
            plot.text = text
            plot.visible(text.isNotEmpty())
            line = info?.line.orEmpty().ifEmpty { result.info }
            meta.text = listOf(about(i), line).filter { it.isNotEmpty() }.joinToString(if (i.kind == Kind.SERIES) "  ·  " else "\n")
            if (result.episodes.isNotEmpty()) showSeasons(result.episodes)
        }
    }

    /** The first time it opens where the viewer finished. */
    private fun showSeasons(all: List<Episode>) {
        seasons.series = item
        seasons.show(all, if (opened) null else Play.next(all))
        opened = true
    }

    private fun playMovie(i: Item) = app.read {
        val p = PlayQueue.of(app, i) ?: return@read
        app.ui { PlayQueue.vod(listOf(p), 0, ask = true); Play.open(this) }
    }

    private fun playEpisode(chosen: Episode) {
        val show = from ?: item ?: return
        val all = details?.episodes ?: return
        PlayQueue.vod(Play.queue(show, all), all.indexOf(chosen).coerceAtLeast(0), ask = true)
        Play.open(this)
    }

    private companion object { const val RETRY = "retry" }
}
