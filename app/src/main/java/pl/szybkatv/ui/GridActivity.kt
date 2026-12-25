package pl.szybkatv.ui

import android.app.Activity
import android.os.Bundle
import pl.szybkatv.core.Kind
import pl.szybkatv.data.Home
import pl.szybkatv.data.Query

/** A whole category in a grid. */
class GridActivity : Activity() {
    private lateinit var grid: StableGrid
    private lateinit var tiles: TileAdapter
    private lateinit var sort: android.widget.Button
    private lateinit var heading: android.widget.TextView
    private var seen = -1
    private var kind = 0
    private var category = 0L

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        kind = intent.getIntExtra("kind", 0)
        category = intent.getLongExtra("category", Query.ALL)
        val look = when { category == Query.RECENT || category == Query.FAVOURITES || category == Query.WATCH -> Look.RECENT; kind == Kind.LIVE -> Look.CHANNEL; else -> Look.POSTER }
        val lives = { tiles.ids.asList().filter { id -> tiles.known(id)?.kind == Kind.LIVE } }
        val width = (resources.displayMetrics.widthPixels - dp(52)) / look.columns
        tiles = TileAdapter(app, look, width)
        grid = StableGrid(this).apply {
            adapter = tiles
            numColumns = look.columns
            verticalSpacing = dp(2)
            setPadding(dp(26), dp(4), dp(26), dp(20))
            clipToPadding = false
            selector = android.graphics.drawable.ColorDrawable(0) // the tile draws the frame
            setOnItemClickListener { _, _, pos, _ -> tiles.at(pos)?.let { Play.click(this@GridActivity, it, if (kind == Kind.LIVE) tiles.ids.asList() else if (it.kind == Kind.LIVE) lives() else listOf(it.id)) } }
            setOnItemLongClickListener { _, _, pos, _ -> tiles.at(pos)?.let { i -> Play.menu(this@GridActivity, i, more(i), favourites = category == Query.FAVOURITES, watch = category == Query.WATCH) { app.changed(); if (it == null) finish() else if (category == Query.FAVOURITES || category == Query.WATCH) removed() else { seen = app.dataVersion; tiles.reload(it.id) } } }; true }
        }
        sort = button("") {
            Dialogs.pick(this, "Kolejność", Dialogs.SORT, app.settings.sort) { app.settings.sort = it; app.changed(); load() }
        }
        heading = label(intent.getStringExtra("title").orEmpty(), 20f, bold = true)
        setContentView(column().apply {
            setBackgroundColor(BG)
            addView(row().apply {
                setPadding(dp(30), dp(16), dp(30), dp(8))
                addView(heading, params(0, WRAP, 1f))
                addView(sort)
            })
            sort.visible(category >= 0)
            addView(grid, params(MATCH, 0, 1f))
        })
        grid.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        app.onDropped = { if (seen != app.dataVersion) removed() }
        if (seen != app.dataVersion) load()
    }

    override fun onPause() { app.onDropped = null; super.onPause() }

    private fun more(i: pl.szybkatv.data.Item) = if (category != Query.RECENT) emptyList() else listOf("Usuń z ostatnio odtwarzanych" to {
        Play.forget(app, i, ::removed)
        Unit
    })

    /** After removing from this list the selection moves to the neighbour, and from an empty list it goes back to the home screen. */
    private fun removed() {
        val at = grid.selectedItemPosition
        load { if (tiles.count == 0) finish() else grid.setSelection(at.coerceIn(0, tiles.count - 1)) }
    }

    private fun load(then: () -> Unit = {}) {
        seen = app.dataVersion
        sort.text = "Sortuj: ${Dialogs.SORT[app.settings.sort].lowercase()}"
        val q = Home.query(app.settings)
        app.read {
            val ids = app.db.ids(Query(kind, category, q.regions, q.minQuality, q.sort, q.adult))
            app.ui { 
                val first = tiles.count == 0
                heading.text = "${intent.getStringExtra("title").orEmpty()} (${ids.size})"
                tiles.show(ids, fresh = true)
                // An empty grid does not take focus, so it gets it only with the first content.
                if (first) grid.requestFocus()
                then()
            }
        }
    }
}
