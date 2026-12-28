package pl.szybkatv

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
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
import org.w3c.dom.Element
import pl.szybkatv.core.*
import pl.szybkatv.data.*
import pl.szybkatv.ui.*
import java.io.File
import java.time.Duration
import javax.xml.parsers.DocumentBuilderFactory

/** Two languages: both files say the same, no Polish is left on English screens and a change works at once. SHOTS=directory saves pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "en-w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class I18nTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val polish = Regex("[ąćęłńóśżźĄĆĘŁŃÓŚŻŹ]")
    /** Shown on purpose in both languages. */
    private val both = setOf("App language (Język)")

    private fun settle(n: Int = 20) = repeat(n) { Thread.sleep(15); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(40)) }
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun texts(a: Activity) = views(a.window.decorView).flatMap { listOf((it as? TextView)?.text, (it as? TextView)?.hint, it.contentDescription) }.mapNotNull { it?.toString()?.trim() }.filter { it.isNotEmpty() }
    private fun <A : Activity> open(c: Class<A>, id: Long = -1): A = Robolectric.buildActivity(c, android.content.Intent(app, c).putExtra("id", id)).setup().get().also { settle(30) }
    private fun shot(a: Activity, name: String) {
        val dir = System.getenv("SHOTS") ?: return; val v = a.window.decorView
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File(dir).mkdirs(); File(dir, "$name-${Texts.locale.language}.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    /** What a screen says, without Polish and without gaps left by a missing text. */
    private fun english(a: Activity) = texts(a).filter { it !in both }.forEach { assertFalse(it, polish.containsMatchIn(it)); assertFalse(it, Regex("%\\d|%s|null").containsMatchIn(it)) }

    @Before fun start() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        Net.halted = true
        Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, Vpn.State.CONFIRMED)
        app.settings.guideUrl = ""
        fun line(group: String, name: String, path: String) = "#EXTINF:-1 group-title=\"$group\",$name\nhttp://h/$path\n"
        File(Source.dir(app).apply { mkdirs() }, "t.m3u").writeText("#EXTM3U\n" + (1..9).joinToString("") { line("News", "News $it", "$it.ts") + line("Comedies", "Comedy $it (2021)", "movie/$it.mp4") + line("", "Drama $it (2019)", "movie/d$it.mp4") } +
            (1..4).joinToString("") { line("Shows", "Star harbour S01E0$it", "series/$it.mp4") })
        val s = app.db.addSource("t", false, "file:t.m3u", "", "", "")
        Importer(app, app.db, { _, _ -> true }) {}.run(app.db.source(s)!!)
    }

    private fun strings(dir: String): Map<String, List<String>> {
        val all = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(File("src/main/res/$dir/strings.xml")).documentElement.childNodes
        return (0 until all.length).mapNotNull { all.item(it) as? Element }.associate { e ->
            val items = e.getElementsByTagName("item")
            e.getAttribute("name") to if (items.length == 0) listOf(e.textContent) else (0 until items.length).map { items.item(it).textContent }
        }
    }

    @Test fun bothFilesSayTheSame() {
        val en = strings("values"); val pl = strings("values-pl")
        assertTrue(en.size > 800); assertEquals(en.keys, pl.keys)
        val place = Regex("%(\\d)\\$[a-z]|%%")
        fun places(l: List<String>) = l.map { t -> place.findAll(t).map { it.value }.toSortedSet() }.toSet()
        for ((k, t) in en) {
            assertEquals(k, places(t), places(pl.getValue(k)))
            for (x in t + pl.getValue(k)) { assertTrue(k, x.isNotBlank()); assertFalse("$k: %s without a number", Regex("%[sd]").containsMatchIn(x)) }
            if (k != "language_app") assertFalse("$k: $t", t.any(polish::containsMatchIn))
        }
    }

    /** A new text in the code instead of the resources; the letters ó are data for joining titles. */
    @Test fun noPolishInTheCode() {
        val bad = File("src/main/java").walk().filter { it.extension == "kt" && it.name != "Merge.kt" }.flatMap { f ->
            f.readLines().filter { "Log." !in it && !it.trim().startsWith("*") && !it.trim().startsWith("//") && !it.trim().startsWith("/*") }.flatMap { l -> Regex("\"([^\"]*)\"").findAll(l.substringBefore(" // ")).map { it.groupValues[1] }.filter(polish::containsMatchIn).map { "${f.name}: $it" } }
        }.toList()
        assertEquals(emptyList<String>(), bad.filterNot { it.startsWith("Db.kt: ") && "na liście" in it })
    }

    @Test fun systemLanguageAndChoice() {
        assertEquals("en", Texts.locale.language); assertEquals("Play", tr(R.string.play))
        app.settings.language = "pl"; app.speak()
        assertEquals("pl", Texts.locale.language); assertEquals("Odtwórz", tr(R.string.play)); assertEquals("pl", app.settings.described)
        assertEquals("Zostało 5 min", Seek.left(5 * 60_000)); assertEquals("S1 O4", EpisodeText.shown("S1 O4"))
        app.settings.language = ""; app.speak()
        assertEquals("5 min left", Seek.left(5 * 60_000).lowercase()); assertEquals("S1 E4", EpisodeText.shown("S1 O4")); assertEquals("en", app.settings.described)
        app.settings.language = "xx"; assertEquals("", app.settings.language)
    }

    @Test @Config(qualifiers = "de-w960dp-h540dp-land-xhdpi") fun otherSystemsGetEnglish() = assertEquals("en", Texts.locale.language)
    @Test @Config(qualifiers = "pl-w960dp-h540dp-land-xhdpi") fun polishSystemsStayPolish() = assertEquals("pl", Texts.locale.language)

    @Test fun choiceBuildsTheScreenAgain() {
        app.settings.section = Options.ABOUT
        val c = Robolectric.buildActivity(SettingsActivity::class.java).setup(); settle()
        assertTrue("Version" in texts(c.get()))
        val o = Options(app).section(Options.ABOUT).single { it.id == "language" }
        assertEquals(listOf("", "pl", "en"), o.choices().map { it.first }); assertTrue(o.tvOnly)
        val before = Texts.version
        o.set("pl"); settle()
        assertEquals(before + 1, Texts.version)
        // Another screen, built in the previous language, is built again when it comes back.
        val again = open(SettingsActivity::class.java); assertTrue("${texts(again)}", "Wersja" in texts(again)); assertTrue("O aplikacji" in texts(again))
    }

    @Test fun settingsInBothLanguages() {
        for (l in listOf("", "pl")) {
            app.settings.language = l; app.speak()
            for (n in SettingsActivity.SECTIONS.indices) { app.settings.section = n; val a = open(SettingsActivity::class.java); shot(a, "settings-$n"); if (l.isEmpty()) english(a); a.finish() }
        }
    }

    @Test fun screensInBothLanguages() {
        val items = app.db.items(app.db.ids(Query(Query.ANY, Query.ALL, emptySet(), 0, 0, false)).toList())
        val film = items.first { it.kind == Kind.MOVIE }.id; val show = items.first { it.kind == Kind.SERIES }.id
        for (l in listOf("", "pl")) {
            app.settings.language = l; app.speak()
            fun <A : Activity> look(c: Class<A>, name: String, id: Long = -1) = open(c, id).also { shot(it, name); if (l.isEmpty()) english(it); it.finish() }
            look(MainActivity::class.java, "main")
            val names = app.db.categories(Home.query(app.settings).with(Query.ANY)).map { it.name }; assertTrue("$names", (if (l.isEmpty()) "No category" else "Bez kategorii") in names)
            look(DetailActivity::class.java, "movie", film); look(DetailActivity::class.java, "series", show)
            look(GuideActivity::class.java, "guide"); look(CategoriesActivity::class.java, "categories"); look(OrderActivity::class.java, "rows"); look(SourcesActivity::class.java, "account")
            look(ErrorsActivity::class.java, "errors"); look(AnalysisActivity::class.java, "analysis")
        }
    }

    /** The longest usual names of everything at once, as in the Polish test. */
    @Test fun playerButtonsFit() {
        val a = open(Activity::class.java); val ui = PlayerUi(a, false); a.setContentView(ui); val no = {}
        ui.buttons(listOf("−10 s" to no, tr(R.string.play) to no, "+30 s" to no, tr(R.string.from_start) to no, tr(R.string.next_episode) to no, tr(R.string.fav_on_button) to no),
            listOf(tr(R.string.sound_one, "English") to no, tr(R.string.subtitles_one, "English") to no, "${tr(R.string.version)}: Home · PL · FHD" to no), 1)
        ui.show(PlayerUi.Mode.FULL); settle(); shot(a, "player-buttons")
        val l = views(ui).filterIsInstance<Button>(); val bar = l[0].parent as View
        for (b in l) assertTrue("${b.text}: ${b.left}-${b.right} of ${bar.width}", b.right <= bar.width && b.width - b.paddingLeft - b.paddingRight >= b.paint.measureText("${b.text}").toInt())
    }
}
