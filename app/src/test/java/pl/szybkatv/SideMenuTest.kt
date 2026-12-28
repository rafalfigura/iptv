package pl.szybkatv

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
import android.view.KeyEvent.*
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import pl.szybkatv.core.Kind
import pl.szybkatv.data.*
import pl.szybkatv.ui.*
import java.io.File
import java.time.Duration

/** The side menu: names of the rows, the way to a row and focus that does not get lost. Everything here is made up; SHOTS=directory saves pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "pl-w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SideMenuTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private lateinit var a: MainActivity
    private val root get() = a.window.decorView
    private val menu get() = views(root).filterIsInstance<SideMenu>().single()
    private val bar get() = views(root).filterIsInstance<TopBar>().single()
    private val rows get() = views(root).filterIsInstance<RowsView>().single()
    private val list get() = views(menu).filterIsInstance<StableList>().single()
    private val names get() = (0 until list.adapter.count).map { n -> list.adapter.getItem(n).let { (it as? Row)?.name ?: "# $it" } }

    @Before fun start() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        Net.halted = true
        Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, Vpn.State.CONFIRMED)
        app.settings.guideUrl = ""; app.settings.type = Query.ANY; app.settings.rowLimit = 0
        fun group(name: String, path: String, title: String, n: Int = 9) = (1..n).joinToString("") { "#EXTINF:-1 group-title=\"$name\",${title.replace("#", "$it")}\nhttp://h/$path${name.hashCode()}$it.mp4\n" }
        File(Source.dir(app).apply { mkdirs() }, "t.m3u").writeText("#EXTM3U\n" +
            listOf("Informacje", "Sport", "Dla dzieci", "Muzyka").joinToString("") { group(it, "", "$it #").replace(".mp4", ".ts") } +
            listOf("Komedie", "Kryminały", "Familijne", "Przygodowe", "Dokumenty", "Klasyka kina").joinToString("") { group(it, "movie/", "Film $it # (2021)") } +
            listOf("Seriale polskie", "Seriale komediowe", "Seriale fantastyczne").joinToString("") { group(it, "series/", "$it # S01E01") })
        val s = app.db.addSource("t", false, "file:t.m3u", "", "", "")
        Importer(app, app.db, { _, _ -> true }) {}.run(app.db.source(s)!!)
        a = Robolectric.buildActivity(MainActivity::class.java).setup().get(); settle(30)
    }

    private fun settle(n: Int = 20) = repeat(n) { Thread.sleep(10); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(30)) }
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun press(vararg codes: Int) { for (c in codes) { a.dispatchKeyEvent(KeyEvent(0, 0, ACTION_DOWN, c, 0)); a.dispatchKeyEvent(KeyEvent(0, 0, ACTION_UP, c, 0)); settle() } }
    private fun focused(): View? = root.findFocus()
    private fun within(v: View, parent: View): Boolean = generateSequence(v as Any?) { (it as? View)?.parent }.any { it === parent }
    private fun openMenu() { assertTrue(bar.menu.requestFocus()); bar.menu.performClick(); settle() }
    private fun pick(n: Int) { list.performItemClick(list.getChildAt(n - list.firstVisiblePosition), n, n.toLong()); settle(40) }
    /** The title of the row with the focus and how far it is from the top of the rows. */
    private fun place(): Pair<String, Int> {
        val row = (0 until rows.childCount).map(rows::getChildAt).single { it.hasFocus() } as ViewGroup
        return "${(row.getChildAt(0) as TextView).text}" to row.top
    }
    private fun shot(name: String) {
        val dir = System.getenv("SHOTS") ?: return
        val b = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888); root.draw(Canvas(b))
        File(dir).mkdirs(); File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test fun showsOnlyNamesOfTheRowsOnTheHomeScreen() {
        bar.menu.requestFocus(); settle(); shot("menu-ikona")
        assertFalse(menu.isOpen); openMenu()
        assertTrue(menu.isOpen); assertSame("the selection starts on the rows", list, focused())
        assertEquals(0, list.selectedItemPosition)
        val shown = Home.entries(app.db, app.settings, Home.query(app.settings)).map { it.name }
        assertTrue("$names", "Komedie" in names && "Na dziś" in names && "Seriale polskie" in names)
        assertEquals("the same rows, without empty ones", shown.filter { it in names }.sorted(), names.filter { "#" !in it }.sorted())
        val tv = names.indexOf("# Kategorie TV"); val films = names.indexOf("# Kategorie filmów"); val series = names.indexOf("# Kategorie seriali")
        assertTrue("the fixed rows stand above the categories: $names", names.indexOf("Na dziś") in 0 until tv)
        assertEquals("in the order of the home screen", shown.filter { it in listOf("Informacje", "Sport", "Dla dzieci", "Muzyka") }, names.subList(tv + 1, films))
        assertEquals(6, series - films - 1); assertEquals(3, names.size - series - 1)
        assertFalse("a heading cannot be selected", list.adapter.isEnabled(tv))
        assertTrue("no numbers: $names", names.none { "(" in it || it.isBlank() })
        shot("menu-otwarte")
    }

    @Test fun chosenRowGoesToTheTop() {
        for (name in listOf("Kryminały", "Sport", "Na dziś", "Seriale polskie")) {
            openMenu(); val n = names.indexOf(name); assertTrue("$name in $names", n >= 0)
            list.setSelection(n); settle(5); pick(n)
            assertFalse(menu.isOpen); assertFalse(menu.isShown)
            val (title, top) = place()
            assertEquals(name, title.substringBefore(" ("))
            assertTrue("$name is $top from the top", top == 0 || !rows.canScrollVertically(1) || !rows.canScrollVertically(-1))
            shot("menu-po-wyborze-$n")
        }
    }

    /** Down goes over the headings. */
    @Test fun arrowsSkipHeadings() {
        openMenu(); val tv = names.indexOf("# Kategorie TV"); list.setSelection(tv - 1); settle(5)
        press(KEYCODE_DPAD_DOWN); assertEquals(tv + 1, list.selectedItemPosition); press(KEYCODE_DPAD_UP); assertEquals(tv - 1, list.selectedItemPosition)
        list.setSelection(names.indexOf("# Kategorie seriali") + 1); settle(5); shot("menu-seriale-w-wszystko")
    }

    @Test fun lastRowIsWhollyVisible() {
        openMenu(); val n = names.size - 1; list.setSelection(n); settle(5); pick(n)
        assertEquals(names[n], place().first.substringBefore(" ("))
        val row = (0 until rows.childCount).map(rows::getChildAt).single { it.hasFocus() }
        assertTrue(row.top >= 0 && row.bottom <= rows.height)
    }

    @Test fun typeChangesTheListAndTheMenuStays() {
        openMenu(); assertTrue(menu.types.selected.requestFocus())
        val films = views(menu.types).single { it.contentDescription == "Filmy" }
        films.requestFocus(); films.performClick(); settle(40)
        assertTrue(menu.isOpen); assertEquals(Kind.MOVIE, app.settings.type); assertSame("the selection stays on the type", films, focused())
        assertTrue("$names", "Komedie" in names && "Sport" !in names && "Seriale polskie" !in names)
        assertEquals("one type needs one heading", listOf("# Kategorie"), names.filter { "#" in it }); assertTrue(names.indexOf("Na dziś") < names.indexOf("# Kategorie"))
        shot("menu-filmy")
        assertNull("OK on the selected type opens nothing", shadowOf(a).nextStartedActivity)
        films.performClick(); settle(); assertSame(list, focused()); assertNull(shadowOf(a).nextStartedActivity)
        val n = names.indexOf("Klasyka kina"); list.setSelection(n); settle(5); pick(n)
        assertEquals("Klasyka kina", place().first.substringBefore(" ("))
    }

    @Test fun focusStaysInsideAndComesBack() {
        openMenu()
        assertSame(menu.types.selected, menu.focusSearch(list, View.FOCUS_UP)); assertSame(list, menu.focusSearch(list, View.FOCUS_DOWN)); assertSame(list, menu.focusSearch(list, View.FOCUS_LEFT))
        val type = menu.types.selected
        assertSame(type, menu.focusSearch(type, View.FOCUS_LEFT)); assertSame(type, menu.focusSearch(type, View.FOCUS_UP)); assertSame(list, menu.focusSearch(type, View.FOCUS_DOWN))
        assertTrue(within(menu.focusSearch(type, View.FOCUS_RIGHT)!!, menu.types))
        press(KEYCODE_DPAD_RIGHT); assertFalse(menu.isOpen); assertFalse(menu.isShown); assertSame(bar.menu, focused())
        openMenu(); a.onBackPressed(); settle(); assertFalse(menu.isOpen); assertSame(bar.menu, focused()); assertFalse(a.isFinishing)
    }

    @Test fun rowChosenOverSearchResults() {
        bar.search.setText("film"); settle(40); assertFalse(rows.isShown)
        openMenu(); val n = names.indexOf("Familijne"); list.setSelection(n); settle(5); pick(n)
        assertEquals("", "${bar.search.text}"); assertTrue(rows.isShown); assertEquals("Familijne", place().first.substringBefore(" ("))
    }

    /** Rows far below are only names until somebody goes there. */
    @Test fun onlyRowsNearTheScreenAreRead() {
        views(bar.types).single { it.contentDescription == "Filmy" }.performClick(); settle(40)
        @Suppress("UNCHECKED_CAST") val all = (RowsView::class.java.getDeclaredField("rows").apply { isAccessible = true }.get(rows) as List<Row>).filter { it.category != null }
        assertEquals(6, all.size); assertNotNull(all[0].items); assertNull("${all.map { it.items?.size }}", all.last().items)
        openMenu(); val n = names.size - 1; list.setSelection(n); settle(5); pick(n)
        assertEquals("read after the jump", 9, all.last().items?.size)
    }

    /** The numbers kept in memory follow every change of what is visible. */
    @Test fun countsFollowHiddenCategoriesAndAccounts() {
        val db = app.db; val q = Home.query(app.settings)
        fun seen(k: Int) = db.categories(q.with(k)).map { "${it.name} ${it.count}" }
        Home.warm(db, app.settings, q)
        assertEquals(13, seen(Query.ANY).size); assertEquals(6, seen(Kind.MOVIE).size); assertEquals(seen(Query.ANY).toSet(), listOf(Kind.LIVE, Kind.MOVIE, Kind.SERIES).flatMap(::seen).toSet())
        db.setHidden(db.categoryIds(Kind.MOVIE, "Komedie"), true); assertFalse("Komedie 9" in seen(Kind.MOVIE)); assertFalse("Komedie 9" in seen(Query.ANY)); assertEquals(6, db.categories(q.with(Kind.MOVIE), hidden = true).size)
        db.unhideAll(); assertTrue("Komedie 9" in seen(Kind.MOVIE))
        val id = db.sources().single().id
        db.replaceHidden(mapOf(id to setOf("${Kind.LIVE}:Sport"))) {}; assertFalse("Sport 9" in seen(Kind.LIVE)); db.unhideAll()
        app.settings.setPaused(id, true); assertTrue(seen(Query.ANY).isEmpty()); app.settings.setPaused(id, false); assertEquals(13, seen(Query.ANY).size)
        File(Source.dir(app), "t.m3u").appendText("#EXTINF:-1 group-title=\"Komedie\",Nowy film (2022)\nhttp://h/movie/nowy.mp4\n")
        Importer(app, db, { _, _ -> true }) {}.run(db.source(id)!!); assertTrue("${seen(Kind.MOVIE)}", "Komedie 10" in seen(Kind.MOVIE))
    }

    @Test fun menuWithoutRowsStillChangesTheType() {
        app.db.sources().forEach { app.settings.setPaused(it.id, true) }; app.changed()
        a = Robolectric.buildActivity(MainActivity::class.java).setup().get(); settle(30)
        openMenu(); assertTrue(names.isEmpty()); assertSame(menu.types.selected, focused())
        a.onBackPressed(); settle(); assertSame(bar.menu, focused())
    }
}
