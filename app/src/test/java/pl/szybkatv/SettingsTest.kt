package pl.szybkatv

import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import pl.szybkatv.core.Secured
import pl.szybkatv.data.Account
import pl.szybkatv.ui.SettingsActivity
import java.util.Calendar

/** Settings: every option is in its section, the remote does not get lost between columns, the password is hidden. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "pl-w960dp-h540dp-land-xhdpi")
class SettingsTest {
    private fun settle() { repeat(12) { Thread.sleep(25); shadowOf(Looper.getMainLooper()).idle() } }
    private fun texts(v: View): List<String> = if (v is ViewGroup) (0 until v.childCount).flatMap { texts(v.getChildAt(it)) } else listOfNotNull((v as? TextView)?.text?.toString()?.takeIf { it.isNotEmpty() })
    private fun SettingsActivity.all() = texts(window.decorView)
    private fun SettingsActivity.press(vararg codes: Int) = codes.forEach { c -> dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, c)); dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, c)); settle() }
    private fun SettingsActivity.at() = window.currentFocus?.let(::texts)?.firstOrNull()

    /** A window without touch mode, as on a TV with a remote. A mode change in Robolectric loses the first focus, so an arrow key brings it back. */
    private fun start() = Robolectric.buildActivity(SettingsActivity::class.java).also { androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false) }.setup().get().also { settle(); it.window.decorView.requestFocus(); if (it.at() == "Wróć") it.press(KeyEvent.KEYCODE_DPAD_DOWN) }

    private fun open(): SettingsActivity {
        val app = org.robolectric.RuntimeEnvironment.getApplication() as App
        val id = app.db.addSource("Moje", true, "http://serwer.example", "jan", "tajne1", "")
        app.accounts[id] = Account(0, 1, "Active", 0)
        return start()
    }

    @Test fun everyOptionHasItsPlace() {
        val a = open()
        val expected = listOf(
            listOf("serwer.example:80", "jan", "Hasło", "bez terminu", "zajęte 0 z 1", "Edytuj", "Spróbuj ponownie", "Wyłącz", "Usuń", "Dodaj konto"),
            listOf("Odśwież teraz", "Jak często", "Dodatkowe źródło", "Kanały z programem"),
            listOf("Publiczny adres IP", "Kraj", "Miasto", "Połączony od", "zawsze włączona", "Otwórz Surfshark"),
            listOf("Następny odcinek", "Pytanie o wznowienie", "Rozmiar napisów", "Tło pod napisami"),
            listOf("Ułóż rzędy", "Kolejność rzędów", "Liczba rzędów kategorii", "Ukryte kategorie", "Język treści", "Jakość", "Łącz wersje tego samego tytułu", "Treści dla dorosłych"),
            listOf("Klucz TMDB", "brak", "Zajęte", "Wyczyść"),
            listOf("Nad innymi aplikacjami"),
            listOf("Wersja", "Sprawdź aktualizacje", "Sprawdzaj automatycznie", "Szukaj aktorów także w Wikidanych", pl.szybkatv.data.Tmdb.NOTICE),
        )
        for ((n, wanted) in expected.withIndex()) {
            val seen = a.all()
            for (w in wanted) assertTrue("${SettingsActivity.SECTIONS[n]}: brak „$w”", w in seen)
            a.press(KeyEvent.KEYCODE_DPAD_DOWN)
        }
        assertEquals("O aplikacji", a.at())
        // The last section is remembered.
        assertEquals("O aplikacji", start().at())
    }

    @Test fun namesOnlyWithManyAccounts() {
        val a = open(); assertFalse("Nazwa" in a.all()); assertFalse("Moje" in a.all())
        val app = org.robolectric.RuntimeEnvironment.getApplication() as App
        assertEquals("Konto 1", app.db.freeName()); app.db.addSource(app.db.freeName(), false, "http://b.example/l", "", "", ""); assertEquals("Konto 2", app.db.freeName())
        app.settings.section = 0
        val b = start(); assertTrue(b.all().containsAll(listOf("Moje", "Konto 1")))
    }

    /** The app does not name formats or other programs; support for both formats stays. */
    @Test fun neutralWords() {
        val word = Regex("(?i)m3u|xtream|get\\.php|tivimate|epg\\.ovh")
        // Strings with a Polish sentence; addresses and file names are not texts.
        val bad = java.io.File("src/main/java").walk().filter { it.extension == "kt" }.flatMap { f -> f.readLines().flatMap { l -> Regex("\"([^\"]*)\"").findAll(l).map { it.groupValues[1] }.filter { word.containsMatchIn(it) && ' ' in it && "SELECT" !in it && "CREATE" !in it }.map { "${f.name}: $it" } } }.toList()
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
        for (f in listOf("values", "values-pl")) assertNull(word.find(java.io.File("src/main/res/$f/strings.xml").readText())?.value)
        val a = open()
        repeat(SettingsActivity.SECTIONS.size) { a.all().forEach { assertFalse(it, word.containsMatchIn(it) && "://" !in it && "/" !in it) }; a.press(KeyEvent.KEYCODE_DPAD_DOWN) }
    }

    @Test fun arrowsStayWhereTheyShould() {
        val a = open()
        assertEquals("Konto IPTV", a.at())
        a.press(KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals("Hasło", a.at())
        a.press(KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_UP); assertEquals("Hasło", a.at())
        a.press(KeyEvent.KEYCODE_DPAD_LEFT); assertEquals("Konto IPTV", a.at())
        a.press(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT); assertEquals("Odśwież teraz", a.at())
        a.press(KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_DOWN); assertEquals("Dodatkowe źródło", a.at())
        @Suppress("DEPRECATION") a.onBackPressed(); assertEquals("Odświeżanie", a.at()); assertFalse(a.isFinishing)
        @Suppress("DEPRECATION") a.onBackPressed(); assertTrue(a.isFinishing)
    }

    @Test fun passwordIsCoveredAndNeverOnScreenshots() {
        val a = open()
        fun secure() = a.window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        assertFalse(a.all().any { "tajne1" in it }); assertFalse(secure())
        a.press(KeyEvent.KEYCODE_DPAD_RIGHT); a.window.currentFocus!!.performClick(); settle()
        assertTrue("tajne1" in a.all()); assertTrue(secure())
        a.press(KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_UP)
        assertFalse(a.all().any { "tajne1" in it }); assertFalse(secure())
    }

    @Test fun datesAndNumbers() {
        fun at(day: Int, hour: Int) = Calendar.getInstance().apply { clear(); set(2026, 11, day, hour, 0) }.timeInMillis
        val now = at(23, 23)
        assertEquals("30.12.2026 · zostało 7 dni", SettingsActivity.until(at(30, 1), now))
        assertEquals("24.12.2026 · został 1 dzień", SettingsActivity.until(at(24, 1), now))
        assertEquals("26.12.2026 · zostały 3 dni", SettingsActivity.until(at(26, 1), now))
        assertEquals("22.12.2026 · po terminie", SettingsActivity.until(at(22, 1), now))
        assertEquals("jutro 22:00", SettingsActivity.next(at(23, 22), 24, now))
        assertEquals("przy najbliższej okazji", SettingsActivity.next(at(20, 22), 24, now))
        assertEquals("20 430", SettingsActivity.number(20430))
        assertEquals("a.example:8080", SettingsActivity.address("http://a.example:8080"))
    }

    @Test fun placeFromTheVpnAnswer() {
        val body = """{"ip":"1.2.3.4","isp":"X","countryCode":"HU","country":"Hungary","city":"Budapest","secured":true}"""
        assertEquals("1.2.3.4", Secured.text(body, "ip")); assertEquals("Budapest", Secured.text(body, "city")); assertEquals("", Secured.text(body, "region"))
        assertEquals("Łódź", Secured.text("""{"city":"\u0141\u00f3d\u017a"}""", "city"))
    }
}
