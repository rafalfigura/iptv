package pl.szybkatv

import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Looper
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import pl.szybkatv.core.Update
import pl.szybkatv.data.Net
import pl.szybkatv.data.Updater
import pl.szybkatv.data.Vpn
import pl.szybkatv.ui.Options
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList

/** Going back to an earlier version: which ones are offered, what blocks it and what happens afterwards. An interceptor answers instead of the network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class)
class BackTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val from = "https://github.com/rafalfigura/iptv/releases/download"
    private val body = "PK".toByteArray() + ByteArray(3000)
    private val replies = HashMap<String, Pair<Int, ByteArray>>()
    private val asked = CopyOnWriteArrayList<String>()
    private val handed = CopyOnWriteArrayList<String>()
    private var mine = apk("0.1.5", 10500)
    private var new: Update.Apk? = apk("0.1.4", 10501)
    private lateinit var u: Updater

    private fun apk(version: String, code: Long, cert: String = "k") = Update.Apk("pl.szybkatv", version, code, setOf(cert))
    private fun vpn(on: Boolean) = Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, if (on) Vpn.State.CONFIRMED else Vpn.State.DISCONNECTED)
    private fun settle() = repeat(12) { Thread.sleep(25); shadowOf(Looper.getMainLooper()).idle() }
    private fun answer(url: String, text: String, code: Int = 200) { replies[url] = code to text.toByteArray() }

    /** A release with the usual file, the list and files of the given earlier versions. */
    private fun release(version: String, vararg files: String): String =
        """{"tag_name":"v$version","assets":[${(listOf("szybka-tv.apk", "back.json") + files.map { "szybka-tv-back-to-$it.apk" }).flatMap { listOf(it, "$it.sha256") }.joinToString(",") { """{"name":"$it","size":${if (it.endsWith(".apk")) body.size else 1},"browser_download_url":"$from/v$version/$it"}""" }}]}"""

    @Before fun start() {
        Net.client = { OkHttpClient.Builder().addInterceptor(Interceptor { c ->
            val url = c.request().url.toString(); asked += url
            val (code, b) = replies[url] ?: (404 to ByteArray(0))
            Response.Builder().request(c.request()).protocol(Protocol.HTTP_1_1).code(code).message("x").body(b.toResponseBody("application/octet-stream".toMediaType())).build()
        }).build() }
        Net.halted = false; vpn(true); app.settings.updateAt = System.currentTimeMillis()
        val hash = MessageDigest.getInstance("SHA-256").digest(body).joinToString("") { "%02x".format(it) }
        answer(Update.tagged("0.1.5"), release("0.1.5", "0.1.4", "0.1.3"))
        answer("$from/v0.1.5/back.json", """[{"version":"0.1.4","code":10501,"database":8},{"version":"0.1.3","code":10502,"database":8}]""")
        for (v in listOf("0.1.4", "0.1.3")) { replies["$from/v0.1.5/szybka-tv-back-to-$v.apk"] = 200 to body; answer("$from/v0.1.5/szybka-tv-back-to-$v.apk.sha256", "$hash  szybka-tv-back-to-$v.apk\n") }
        u = updater()
    }
    private fun updater() = Updater(app).apply { read = { f -> if (f == null) mine else new }; hand = { assertTrue(it.isFile); handed += it.name } }
    @After fun stop() { app.setPlaying(this, true); app.setPlaying(this, false); Net.halted = false }

    private fun offered(by: Updater = u): List<Update.Earlier> { var got = emptyList<Update.Earlier>(); by.earlier { got = it }; settle(); return got }

    @Test fun codesAreTheSameInTheAppAndInTheBuild() {
        assertEquals(10400L, Update.code("0.1.4")); assertEquals(1_020_300L, Update.code("1.2.3")); assertNull(Update.code("0.1.100")); assertNull(Update.code("0.1"))
        for ((code, v) in listOf(10400L to "0.1.4", 10402L to "0.1.4", 1_020_301L to "1.2.3", 9900L to "0.0.99")) assertEquals(v, Update.origin(code))
        val built = app.packageManager.getPackageInfo(app.packageName, 0)
        assertEquals(Update.code(built.versionName!!), built.longVersionCode)
    }

    @Test fun choosesDownloadsChecksAndInstalls() {
        val all = offered()
        assertEquals(listOf("0.1.4", "0.1.3"), all.map { it.version }); assertEquals("", u.backText); assertEquals(Updater.Step.IDLE, u.step)
        u.goBack(all[0]); settle()
        assertEquals(listOf("szybka-tv-back-to-0.1.4.apk"), handed.toList()); assertEquals(Updater.Step.INSTALLING, u.step); assertEquals("", u.text)
        assertFalse(File(app.cacheDir, "back").exists())
        u.result(Intent().putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE_ABORTED))
        assertEquals("Instalacja anulowana", u.backText); assertEquals(Updater.Step.IDLE, u.step); assertEquals("", u.text)
    }

    @Test fun afterGoingBackTheLeftVersionIsNotOfferedAgain() {
        mine = apk("0.1.4", 10501); u = updater()
        answer(Update.LATEST, release("0.1.5")); u.now(); settle()
        assertEquals("Wersję 0.1.5 zamieniono na 0.1.4. Zaproponuję dopiero nowszą.", u.text); assertEquals("nic się nie pobiera", listOf(Update.LATEST), asked.toList())
        // One more step back is possible, because the older file has a higher code.
        assertEquals(listOf("0.1.3"), offered().map { it.version })
        // The next release comes as an ordinary update.
        new = apk("0.1.6", 10600); val hash = String(replies["$from/v0.1.5/szybka-tv-back-to-0.1.4.apk.sha256"]!!.second).take(64)
        answer(Update.LATEST, release("0.1.6")); replies["$from/v0.1.6/szybka-tv.apk"] = 200 to body; answer("$from/v0.1.6/szybka-tv.apk.sha256", "$hash  szybka-tv.apk")
        u.now(); settle(); assertEquals(Updater.Step.READY, u.step); assertEquals("0.1.6", u.version)
        // A downloaded update survives an interrupted way back.
        u.goBack(Update.Earlier("0.1.3", 10502, 8, null)); settle(); assertEquals(Updater.Step.READY, u.step); assertEquals("Wydanie nie ma pliku wersji 0.1.3.", u.backText)
    }

    @Test fun olderDatabaseBlocksWithAReason() {
        assertEquals(8, app.db.readableDatabase.version)
        answer("$from/v0.1.5/back.json", """[{"version":"0.1.4","code":10501,"database":7},{"version":"0.1.2","code":10502,"database":8}]""")
        val all = offered(); assertEquals(2, all.size)
        assertTrue("nie otworzy obecnej bazy" in u.blocked(all[0])!!); assertTrue("nie ma pliku" in u.blocked(all[1])!!)
        asked.clear(); u.goBack(all[0]); settle(); assertTrue(asked.isEmpty()); assertTrue(handed.isEmpty()); assertTrue("zablokowany" in u.backText)
        assertNull(Update.blocked(Update.Earlier("0.1.4", 10501, 9, Update.Release("0.1.4", "a", "b", 1, "c")), 8))
    }

    @Test fun badFilesAreNotInstalled() {
        val first = offered()[0]
        fun refused(why: String) { u.goBack(first); settle(); assertEquals(why, u.backText); assertEquals(Updater.Step.IDLE, u.step); assertFalse(File(app.cacheDir, "back").exists()); assertTrue(handed.isEmpty()) }
        new = apk("0.1.4", 10501, "obcy"); refused("Plik ma inny podpis niż ta aplikacja")
        new = apk("0.1.4", 10400); refused("Pobrany plik jest starszy niż ta wersja")
        new = apk("0.1.3", 10501); refused("Plik ma inny numer wersji niż wydanie")
        new = apk("0.1.4", 10502); refused("Plik ma inny numer wersji niż wydanie")
        new = apk("0.1.4", 10501)
        answer("$from/v0.1.5/szybka-tv-back-to-0.1.4.apk.sha256", "0".repeat(64) + "  szybka-tv-back-to-0.1.4.apk"); refused("Plik ma inną sumę kontrolną niż wydanie")
        replies -= "$from/v0.1.5/szybka-tv-back-to-0.1.4.apk.sha256"; refused("To wydanie nie ma poprzednich wersji")
    }

    @Test fun foreignOrStrangeListsGiveNothing() {
        val r = release("0.1.5", "0.1.4")
        fun got(list: String, release: String = r) = Update.earlier(release, list, mine)
        for (bad in listOf("", "{}", "[1]", "[{}]", """[{"version":"0.1.4","code":10400,"database":8}]""", """[{"version":"0.1.6","code":10501,"database":8}]""", """[{"version":"../x","code":10501,"database":8}]""")) assertTrue(bad, got(bad).isEmpty())
        val ok = """[{"version":"0.1.4","code":10501,"database":8}]"""
        assertNotNull(got(ok).single().file); assertNull(got(ok, r.replace("rafalfigura", "ktos")).single().file); assertNull(Update.list(r.replace("rafalfigura", "ktos")))
    }

    @Test fun nothingWithoutVpnDuringPlaybackOrBeforeARelease() {
        vpn(false); assertTrue(offered().isEmpty()); assertEquals("Najpierw połącz Surfsharka", u.backText)
        vpn(true); app.setPlaying(this, true); assertTrue(offered().isEmpty()); assertEquals("Najpierw zatrzymaj odtwarzanie", u.backText); assertTrue(asked.isEmpty())
        app.setPlaying(this, false)
        mine = apk("0.1.7", 10700); u = updater(); assertTrue(offered().isEmpty()); assertEquals("To wydanie nie ma poprzednich wersji", u.backText)
    }

    @Test fun settingsAskBeforeAnything() {
        assertTrue(Options(app).section(Options.SECTIONS.size - 1).any { it.id == Options.BACK && it.name == "Wróć do poprzedniej wersji" })
        // The screen uses the updater of the app itself.
        app.updater.apply { read = u.read; hand = u.hand }
        shadowOf(app.packageManager).setCanRequestPackageInstalls(true)
        val a = Robolectric.buildActivity(android.app.Activity::class.java).setup().get()
        pl.szybkatv.ui.Install.back(a); settle()
        val pick = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals(listOf("Wersja 0.1.4", "Wersja 0.1.3"), shadowOf(pick).items.map { "$it" })
        shadowOf(pick).clickOnItem(0); settle()
        val sure = ShadowAlertDialog.getLatestAlertDialog()
        assertEquals("Wrócić do wersji 0.1.4?", "${shadowOf(sure).title}"); assertTrue("Do wersji 0.1.5 nie da się potem wrócić" in "${shadowOf(sure).message}"); assertTrue(handed.isEmpty())
        sure.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); settle()
        assertEquals(listOf("szybka-tv-back-to-0.1.4.apk"), handed.toList())
    }
}
