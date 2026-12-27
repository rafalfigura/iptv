package pl.szybkatv

import android.app.Activity
import android.os.Looper
import android.widget.FrameLayout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import pl.szybkatv.core.Kind
import pl.szybkatv.data.Home
import pl.szybkatv.data.Importer
import pl.szybkatv.data.Query
import pl.szybkatv.data.Source
import pl.szybkatv.ui.Look
import pl.szybkatv.ui.Row
import pl.szybkatv.ui.RowActions
import pl.szybkatv.ui.RowList
import pl.szybkatv.ui.RowsView
import java.io.File

/** Removing the last item from the history: the row disappears and the selection stays on the rows. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "pl-w960dp-h540dp-land-xhdpi")
class EmptyHistoryTest {
    @Test fun lastEntryTakesTheRowAway() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val app = activity.application as App
        val file = File(Source.dir(app).apply { mkdirs() }, "t.m3u")
        file.writeText("#EXTM3U\n" + listOf("Film Jeden (2001)", "Film Dwa (2002)").joinToString("") { "#EXTINF:-1 group-title=\"Filmy\",$it\nhttp://h/movie/${it.replace(' ', '_')}.mp4\n" })
        val id = app.db.addSource("t", false, "file:t.m3u", "", "", "")
        Importer(app, app.db, { _, _ -> true }) {}.run(app.db.source(id)!!)
        val q = Query(Query.ANY, Query.ALL, emptySet(), 0, 0, false)
        val film = app.db.items(app.db.ids(q).toList()).first { it.kind == Kind.MOVIE }
        app.db.markPlayed(film.key)

        fun rows(): List<Row> {
            val h = Home.load(app.db, app.guide, app.settings, q)
            return listOfNotNull(if (h.recent.isEmpty()) null else Row("recent", "Ostatnio odtwarzane", Look.RECENT, items = h.recent), Row(Row.TODAY, "Na dziś", Look.TODAY, items = h.today))
        }
        val view = RowsView(activity, RowActions({ _, _ -> }, { _, _ -> }, {}, {}, {}, {}, {}))
        activity.setContentView(FrameLayout(activity).apply { addView(view, 1920, 1080) })
        fun settle() = repeat(5) { shadowOf(Looper.getMainLooper()).idle() }
        view.show(rows(), q, keep = false); settle()
        view.focusFirst(); settle()
        assertEquals("recent", view.mark()?.row)

        app.db.forgetPlayed(listOf(film.key))
        val left = rows(); assertEquals(listOf(Row.TODAY), left.map { it.id })
        view.show(left, q, keep = true); settle()
        assertEquals(Row.TODAY, view.mark()?.row)
        assertTrue(view.findFocus() !is RowList)
    }
}
