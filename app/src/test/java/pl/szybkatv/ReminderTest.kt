package pl.szybkatv

import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.content.Context
import android.content.DialogInterface
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.KeyEvent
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
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowSettings
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Reminder
import pl.szybkatv.core.Reminding
import pl.szybkatv.core.Timeline
import pl.szybkatv.data.*
import pl.szybkatv.ui.*
import java.io.File
import java.time.Duration

/** Reminders about broadcasts: when, in what words, and what the card over the screen does. Everything here is made up; SHOTS=directory saves pictures. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class, qualifiers = "pl-w960dp-h540dp-land-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReminderTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val now = System.currentTimeMillis()
    private val min = Timeline.MINUTE

    @Before fun start() {
        androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
        Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, Vpn.State.DISCONNECTED)
        app.settings.guideUrl = ""
        File(Source.dir(app).apply { mkdirs() }, "t.m3u").writeText("#EXTM3U\n" + (1..5).joinToString("") { "#EXTINF:-1 group-title=\"PL | Kanaly\",PL | Kanal Testowy $it\nhttp://h/$it.ts\n" })
        val s = app.db.addSource("t", false, "file:t.m3u", "", "", "")
        Importer(app, app.db, { _, _ -> true }) {}.run(app.db.source(s)!!)
        ShadowSettings.setCanDrawOverlays(true)
    }

    private fun channel(n: Int) = app.db.items(app.db.ids(Query(Kind.LIVE, Query.ALL, emptySet(), 0, 0, false)).toList()).first { it.name.endsWith("$n") }
    private fun settle(ms: Long = 0) { repeat(12) { Thread.sleep(15); shadowOf(Looper.getMainLooper()).idle() }; if (ms > 0) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms)); repeat(8) { Thread.sleep(15); shadowOf(Looper.getMainLooper()).idle() } } }
    private fun views(v: View): List<View> = listOf(v) + if (v is ViewGroup) (0 until v.childCount).flatMap { views(v.getChildAt(it)) } else emptyList()
    private fun texts(v: View) = views(v).filterIsInstance<TextView>().map { "${it.text}" }
    private fun press(code: Int) { val v = app.card.view!!; v.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, code, 0)); v.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_UP, code, 0)); settle() }
    /** Starts in a minute, so it is due at once. */
    private fun due(n: Int = 2, title: String = "Wieczorne wieści") { channel(n).let { app.reminders.add(it.key, it.name, title, now + min, now + 61 * min, now - 10 * min) }; app.card.check(); settle() }
    private fun alarm() = shadowOf(app.getSystemService(Context.ALARM_SERVICE) as AlarmManager).peekNextScheduledAlarm()
    private fun shot(v: View, name: String) {
        val dir = System.getenv("SHOTS") ?: return
        val b = Bitmap.createBitmap(v.width, v.height, Bitmap.Config.ARGB_8888); v.draw(Canvas(b))
        File(dir).mkdirs(); File(dir, "$name.png").outputStream().use { b.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    // --- when and in what words ---

    @Test fun wordsAndTimes() {
        val r = Reminder("k", "Kanal", "Film", now + 60 * min, now + 120 * min, Reminding.at(now + 60 * min, now))
        assertEquals(now + 58 * min, r.at); assertEquals("too late for two minutes", now + min, Reminding.at(now + min, now))
        assertNull(Reminding.due(listOf(r), now, true)); assertSame(r, Reminding.due(listOf(r), r.at, false)); assertNull("over", Reminding.due(listOf(r), r.stop, true))
        assertNull(Reminding.due(listOf(r.copy(missed = true)), r.at, false)); assertNotNull(Reminding.due(listOf(r.copy(missed = true)), r.at, true)); assertNull(Reminding.next(listOf(r.copy(missed = true))))
        assertEquals("Za 2 min", Reminding.words(r, r.at)); assertEquals("Za 1 min", Reminding.words(r, r.start - 1)); assertEquals("Teraz się zaczyna", Reminding.words(r, r.start + 59_000)); assertEquals("Trwa od 12 min", Reminding.words(r, r.start + 12 * min))
    }

    @Test fun followsTheGuide() {
        val r = Reminder("k", "Kanal", "Film", now + 60 * min, now + 120 * min, now + 58 * min)
        val moved = Reminding.moved(r, listOf(Triple("Film", now + 200 * min, now + 260 * min), Triple("Film", now + 75 * min, now + 135 * min), Triple("Inny", now + 60 * min, now + 75 * min)), now)
        assertEquals(now + 75 * min, moved.start); assertEquals(now + 73 * min, moved.at); assertEquals(now + 135 * min, moved.stop)
        assertEquals("a title that is gone stays", r, Reminding.moved(r, listOf(Triple("Inny", now + 60 * min, now + 75 * min)), now))
        assertEquals("a repeat in the evening is something else", r, Reminding.moved(r, listOf(Triple("Film", now + 600 * min, now + 660 * min)), now))
        assertEquals("the number of an episode does not matter", now + 65 * min, Reminding.moved(r.copy(title = "Serial"), listOf(Triple("Serial odc. 5", now + 65 * min, now + 90 * min)), now).start)
    }

    @Test fun keptAndAlarmed() {
        app.reminders.add("a", "Kanal A", "Późniejszy", now + 180 * min, now + 240 * min); app.reminders.add("b", "Kanal B", "Wcześniejszy", now + 60 * min, now + 90 * min)
        assertEquals(listOf("Wcześniejszy", "Późniejszy"), app.reminders.all.map { it.title }); assertTrue(app.reminders.has("b", now + 60 * min))
        @Suppress("DEPRECATION") assertEquals(now + 58 * min, alarm()!!.triggerAtTime); @Suppress("DEPRECATION") assertEquals("a sleeping box is not woken up", AlarmManager.RTC, alarm()!!.type)
        assertEquals("the same after a restart of the app", app.reminders.all, Reminders(app).all)
        app.reminders.all.forEach { app.reminders.remove(it.id) }; assertNull(alarm()); assertTrue(Reminders(app).all.isEmpty())
    }

    // --- the card ---

    @Test fun turnsTheChannelOnFromAnotherApp() {
        due(); val v = app.card.view!!
        assertTrue("${texts(v)}", texts(v).any { it == "Za 1 min" } && "Wieczorne wieści" in texts(v) && texts(v).any { channel(2).name in it })
        press(KeyEvent.KEYCODE_DPAD_CENTER); assertNotNull("OK meant for the other app chooses nothing", app.card.view)
        v.measure(View.MeasureSpec.makeMeasureSpec(v.context.dp(380), View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)); v.layout(0, 0, v.measuredWidth, v.measuredHeight); shot(v, "nowe-przypomnienie")
        settle(1_500); views(v).filterIsInstance<Button>().first { "${it.text}" == "Włącz" }.performClick(); settle(100)
        assertEquals(PlayerActivity::class.java.name, shadowOf(app).nextStartedActivity.component!!.className)
        assertEquals(channel(2).id, PlayQueue.channels!![PlayQueue.index]); assertEquals("the remote goes through all channels", 5, PlayQueue.size)
        assertNull(app.card.view); assertTrue(app.reminders.all.isEmpty())
    }

    @Test fun backClosesAndTheNextOneFollows() {
        due(2, "Pierwszy"); channel(3).let { app.reminders.add(it.key, it.name, "Drugi", now + 2 * min, now + 30 * min, now - 10 * min) }
        settle(1_500); press(KeyEvent.KEYCODE_BACK); settle()
        assertTrue("${texts(app.card.view!!)}", "Drugi" in texts(app.card.view!!)); settle(1_500); press(KeyEvent.KEYCODE_BACK)
        assertNull(app.card.view); assertTrue(app.reminders.all.isEmpty()); assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun unseenWaitsForTheApp() {
        ShadowSettings.setCanDrawOverlays(false); due()
        assertNull(app.card.view); assertTrue(app.reminders.all.single().missed); assertNull(alarm())
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup(); settle()
        assertNotNull("in our own app without a permission", app.card.view)
        settle(61_000); assertNull(app.card.view); assertTrue("seen here, so it is over", app.reminders.all.isEmpty())
        a.pause().stop().destroy()
    }

    /** Nobody answered over another app: it comes back once, when Szybka TV opens. */
    @Test fun unansweredComesBackLater() {
        due(); assertNotNull(app.card.view); settle(61_000)
        assertNull(app.card.view); assertTrue(app.reminders.all.single().missed)
        val a = Robolectric.buildActivity(SettingsActivity::class.java).setup(); settle(); assertNotNull(app.card.view)
        a.pause(); assertNull("no window is left behind", app.card.view); settle(1_000); assertNotNull("over the next app", app.card.view)
        a.stop().destroy(); settle(1_500); press(KeyEvent.KEYCODE_BACK)
    }

    @Test fun playerGivesWay() {
        PlayQueue.live(longArrayOf(channel(1).id), 0)
        val c = Robolectric.buildActivity(PlayerActivity::class.java).setup(); settle(); assertTrue(app.playing)
        due(1); assertNull("this channel is on already", app.card.view); assertTrue(app.reminders.all.isEmpty())
        due(4); settle(1_500); views(app.card.view!!).filterIsInstance<Button>().first().performClick(); settle(100)
        assertTrue(c.get().isFinishing); assertFalse(app.playing); assertEquals(channel(4).id, PlayQueue.channels!![PlayQueue.index])
        c.pause().stop().destroy()
    }

    // --- choosing ---

    @Test fun chosenAndRemoved() {
        ShadowSettings.setCanDrawOverlays(false)
        val a = Robolectric.buildActivity(Activity::class.java).setup().get(); val tv = channel(1); val p = Programme("Koncert", now + 100 * min, now + 160 * min, "Opis.")
        fun dialog() = ShadowDialog.getLatestDialog() as AlertDialog
        fun ok() { dialog().getButton(DialogInterface.BUTTON_POSITIVE).performClick(); settle() }
        Play.programme(a, tv, p, listOf(tv.id)); settle(); assertEquals("Przypomnij", "${dialog().getButton(DialogInterface.BUTTON_POSITIVE).text}"); ok()
        assertTrue(app.reminders.has(tv.key, p.start)); assertEquals("Otwórz ustawienia", "${dialog().getButton(DialogInterface.BUTTON_POSITIVE).text}"); dialog().dismiss()
        val o = Options(app).section(Options.SECTIONS.indexOf("Przypomnienia")); assertTrue(o.any { it.name == "Koncert" && tv.name in it.value() }); assertTrue(o.single { it.id == Options.OVERLAY }.value().startsWith("brak zgody"))
        Play.programme(a, tv, p, listOf(tv.id)); settle(); assertEquals("Usuń przypomnienie", "${dialog().getButton(DialogInterface.BUTTON_POSITIVE).text}"); ok()
        assertTrue(app.reminders.all.isEmpty())
        val before = dialog(); Play.programme(a, tv, p, listOf(tv.id)); settle(); ok(); assertNotSame(before, dialog()); assertNotEquals("asked only once", "Otwórz ustawienia", "${dialog().getButton(DialogInterface.BUTTON_POSITIVE).text}")
        app.settings.section = Options.SECTIONS.indexOf("Przypomnienia")
        val s = Robolectric.buildActivity(SettingsActivity::class.java).setup(); settle(); assertTrue("Koncert" in texts(s.get().window.decorView)); shot(s.get().window.decorView, "nowe-ustawienia-przypomnien"); s.pause().stop().destroy()
    }
}
