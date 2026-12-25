package pl.szybkatv.data

import pl.szybkatv.App
import pl.szybkatv.core.RowOrder

/** Arranging rows, shared by the TV screen and the page on the phone. */
object RowEdit {
    /** Rows including hidden ones; the same category from two playlists is one line. Reads the database. */
    fun list(app: App, type: Int): List<Home.Entry> = Home.entries(app.db, app.settings, Home.query(app.settings).with(type), hidden = true).groupBy { it.key }
        .map { (_, same) -> Home.Entry(same[0].key, same[0].name, same[0].category, same.all { it.hidden }, same.sumOf { it.count }) }

    /** [watch]: it was "To watch" that has just been moved. */
    fun save(app: App, type: Int, keys: List<String>, watch: Boolean) {
        val s = app.settings
        s.setRowOwn(type, RowOrder.own(keys, s.rowOwn(type).orEmpty(), watch))
        s.setRowPins(type, RowOrder.pins(keys, s.rowPins(type)))
        s.setRowMode(type, RowOrder.OWN)
        app.changed()
    }

    fun hide(app: App, type: Int, r: Home.Entry, off: Boolean) {
        if (r.category == null) { app.settings.setRowOff(type, r.key, off); app.changed() }
        else app.write { app.db.setHidden(app.db.categoryIds(r.category.kind, r.category.raw), off); app.ui { app.changed() } }
    }

    fun pin(app: App, type: Int, key: String): Boolean {
        val s = app.settings
        val pinned = key in s.rowPins(type)
        s.setRowPins(type, if (pinned) s.rowPins(type) - key else listOf(key) + s.rowPins(type))
        app.changed()
        return !pinned
    }
}
