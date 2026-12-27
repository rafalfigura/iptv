package pl.szybkatv

import android.app.Activity
import android.view.View
import android.view.View.MeasureSpec.EXACTLY
import android.view.View.MeasureSpec.makeMeasureSpec
import android.view.ViewGroup
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import pl.szybkatv.data.*
import pl.szybkatv.ui.*
import java.io.File
import java.util.concurrent.CountDownLatch

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "pl-w960dp-h540dp-xhdpi")
class RowsTest {
    private fun tiles(v: View): List<Tile> = if (v is Tile) listOf(v) else if (v is ViewGroup) (0 until v.childCount).flatMap { tiles(v.getChildAt(it)) } else emptyList()
    private fun item(t: Tile) = Tile::class.java.getDeclaredField("item").apply { isAccessible = true }.get(t)

    /** The row left the screen before the database answered and comes back without being bound again. */
    @Test fun rowLoadedOffScreenIsNotEmpty() {
        val a = Robolectric.buildActivity(Activity::class.java).setup().get()
        val app = a.application as App
        File(Source.dir(app).apply { mkdirs() }, "t.m3u").writeText("#EXTM3U\n" + (1..12).joinToString("") { g -> (1..9).joinToString("") { "#EXTINF:-1 group-title=\"Grupa $g\",Kanal $g $it\nhttp://h/$g/$it.ts\n" } })
        val id = app.db.addSource("t", false, "file:t.m3u", "", "", "")
        Importer(app, app.db, { _, _ -> true }) {}.run(app.db.source(id)!!)
        val q = Query(Query.ANY, Query.ALL, emptySet(), 0, 0, false)
        val rows = app.db.categories(q).map { Row("c${it.id}", it.name, Look.CHANNEL, it) }
        assertEquals(12, rows.size)

        val view = RowsView(a, RowActions({ _, _ -> }, { _, _ -> }, {}, {}, {}, {}, {}))
        a.setContentView(view)
        fun lay() { view.measure(makeMeasureSpec(1920, EXACTLY), makeMeasureSpec(1080, EXACTLY)); view.layout(0, 0, 1920, 1080) }
        val gate = CountDownLatch(1)
        app.read { gate.await() }
        view.show(rows, q, keep = false); lay()
        assertTrue(tiles(view).isNotEmpty()); assertTrue(tiles(view).all { item(it) == null })
        repeat(4) { view.scrollBy(0, 300) }
        gate.countDown()
        val done = CountDownLatch(1); app.read { done.countDown() }; done.await()
        ShadowLooper.idleMainLooper(); lay()
        repeat(4) { view.scrollBy(0, -300) }; lay()
        val empty = tiles(view).count { item(it) == null }
        assertEquals("puste kafelki", 0, empty)
    }

    @Test fun pausedListIsLeftAlone() {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as App
        assertFalse(app.settings.paused(7)); app.settings.setPaused(7, true); assertTrue(app.settings.paused(7)); assertFalse(app.settings.paused(8))
        app.settings.setAttempts(7, null); assertTrue(app.settings.paused(7))
        app.settings.setPaused(7, false); assertFalse(app.settings.paused(7))
    }
}
