package pl.szybkatv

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
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import pl.szybkatv.core.Update
import pl.szybkatv.data.Net
import pl.szybkatv.data.Updater
import pl.szybkatv.data.Vpn
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList

/** Update: where a file may come from, what may be installed and when asking is allowed at all. An interceptor answers instead of the network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class)
class UpdateTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val asked = CopyOnWriteArrayList<String>()
    private val headers = CopyOnWriteArrayList<String>()
    private val file = "https://github.com/rafalfigura/iptv/releases/download/v0.9.9/szybka-tv.apk"
    private val store = "https://release-assets.githubusercontent.com/x?sig=1"
    private val body = "PK".toByteArray() + ByteArray(5000)
    private fun hash(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private var reply: (String) -> Triple<Int, ByteArray, String> = { u -> when (u) { Update.LATEST -> Triple(200, json().toByteArray(), ""); "$file.sha256" -> Triple(200, "${hash(body)}  szybka-tv.apk\n".toByteArray(), ""); file -> Triple(302, ByteArray(0), store); store -> Triple(200, body, ""); else -> Triple(500, ByteArray(0), "") } }
    private var new: Update.Apk? = Update.Apk("pl.szybkatv", "0.9.9", 99, setOf("k"))
    private val handed = CopyOnWriteArrayList<Long>()
    private lateinit var u: Updater

    private fun json(tag: String = "v0.9.9", name: String = "szybka-tv.apk", url: String = file, size: Int = body.size) =
        """{"tag_name":"$tag","assets":[{"name":"inne.txt","size":1,"browser_download_url":"https://github.com/rafalfigura/iptv/releases/download/v0.9.9/inne.txt"},{"name":"$name","size":$size,"browser_download_url":"$url"},{"name":"$name.sha256","size":80,"browser_download_url":"$url.sha256"}]}"""

    private fun vpn(on: Boolean) = Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, if (on) Vpn.State.CONFIRMED else Vpn.State.DISCONNECTED)
    private fun settle() = repeat(12) { Thread.sleep(25); shadowOf(Looper.getMainLooper()).idle() }

    @Before fun start() {
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { c ->
            val url = c.request().url.toString(); asked += url; headers += c.request().headers.toString()
            val (code, b, to) = reply(url)
            Response.Builder().request(c.request()).protocol(Protocol.HTTP_1_1).code(code).message("x").apply { if (to.isNotEmpty()) header("Location", to) }.body(b.toResponseBody("application/octet-stream".toMediaType())).build()
        }).build()
        Net.client = { client }; Net.halted = false
        vpn(true); app.settings.updateAt = 0
        u = Updater(app).apply { read = { f -> if (f == null) Update.Apk("pl.szybkatv", "0.6.0", 60, setOf("k")) else new }; hand = { handed += it.length() } }
    }
    @After fun stop() { app.setPlaying(this, true); app.setPlaying(this, false); Net.halted = false }

    @Test fun releaseNeedsTagAndFile() {
        assertEquals("0.9.9", Update.release(json())!!.version); assertEquals(file, Update.release(json())!!.url)
        for (bad in listOf(json(tag = "0.9.9"), json(tag = "v99"), json(tag = "v1.2"), json(tag = "v1.2.3-beta"), json(name = "inna.apk"), json(url = "https://github.com/ktos/iptv/releases/download/v0.9.9/szybka-tv.apk"), json().replace("szybka-tv.apk.sha256", "x"), json(url = "http://github.com/rafalfigura/iptv/releases/download/v0.9.9/szybka-tv.apk"), "<html>", "{}")) assertNull(bad, Update.release(bad))
    }

    @Test fun versionsAreComparedAsNumbers() {
        for ((a, b) in listOf("0.1.10" to "0.1.9", "0.2.0" to "0.1.99", "1.0.0" to "0.9.9", "0.1.0" to "0.0.9", "0.1.0" to "")) { assertTrue("$a > $b", Update.newer(a, b)); assertFalse("$b < $a", Update.newer(b, a)) }
        assertFalse(Update.newer("0.1.0", "0.1.0"))
    }

    @Test fun onlyGithubOverHttps() {
        for (ok in listOf(Update.LATEST, file, store, "https://objects.githubusercontent.com/a")) assertTrue(ok, Update.trusted(ok))
        for (bad in listOf("http://github.com/a", "https://github.com.zly.pl/a", "https://zlygithub.com/a", "https://githubusercontent.com.zly.pl/a", "https://github.com@zly.pl/a", "https://github.com:8443/a", "https://gist.github.com/a", "ftp://github.com/a", "")) assertFalse(bad, Update.trusted(bad))
    }

    @Test fun fileMustBeThisAppNewerAndSigned() {
        val mine = Update.Apk("pl.szybkatv", "0.6.0", 60, setOf("k"))
        assertNull(Update.refusal(mine, Update.Apk("pl.szybkatv", "0.6.1", 61, setOf("k"))))
        assertEquals("Masz najnowszą wersję", Update.refusal(mine, Update.Apk("pl.szybkatv", "0.6.0", 60, setOf("k"))))
        for (bad in listOf(null, Update.Apk("inna", "0.6.1", 61, setOf("k")), Update.Apk("pl.szybkatv", "0.6.1", 61, setOf("x")), Update.Apk("pl.szybkatv", "0.6.1", 61, setOf("k", "x")), Update.Apk("pl.szybkatv", "0.6.1", 61, emptySet()), Update.Apk("pl.szybkatv", "0.5.9", 59, setOf("k")))) assertNotNull(Update.refusal(mine, bad))
        assertNotNull("bez znajomości własnego podpisu nic", Update.refusal(Update.Apk("pl.szybkatv", "0.6.0", 60, emptySet()), Update.Apk("pl.szybkatv", "0.6.1", 61, emptySet())))
    }

    @Test fun downloadsInTheBackgroundAndWaitsForOk() {
        u.auto(); settle()
        assertEquals(listOf(Update.LATEST, "$file.sha256", file, store), asked.toList()); assertEquals(Updater.Step.READY, u.step); assertEquals("0.9.9", u.version); assertTrue(handed.isEmpty())
        assertFalse(headers.any { "Authorization" in it || "Cookie" in it })
        u.auto(); settle(); assertEquals("raz na dobę", 4, asked.size)
        app.settings.updateAt = System.currentTimeMillis() - 25 * 3600_000L; u.auto(); settle(); assertEquals("ta sama wersja nie pobiera się drugi raz", 5, asked.size); assertEquals(Updater.Step.READY, u.step)
        u.install(); settle(); assertEquals(listOf(body.size.toLong()), handed.toList())
        // After a restart the downloaded file still waits, and after an update it disappears.
        val again = Updater(app).apply { read = u.read }; again.start(); settle(); assertEquals(Updater.Step.READY, again.step)
        val updated = Updater(app).apply { read = { f -> if (f == null) Update.Apk("pl.szybkatv", "0.9.9", 99, setOf("k")) else new } }; updated.start(); settle()
        assertEquals(Updater.Step.IDLE, updated.step); assertFalse(File(app.cacheDir, "update").exists())
    }

    @Test fun switchedOffMeansSilence() { app.settings.autoUpdate = false; u.auto(); settle(); assertTrue(asked.isEmpty()); u.now(); settle(); assertEquals(Updater.Step.READY, u.step); app.settings.autoUpdate = true }

    @Test fun askingDoesNotWaitForARefresh() {
        val gate = java.util.concurrent.CountDownLatch(1); app.afterImports { gate.await() }
        u.now(); settle(); assertEquals(Updater.Step.READY, u.step); gate.countDown()
    }

    @Test fun nothingWithoutVpnOrDuringPlayback() {
        vpn(false); u.auto(); u.now(); settle(); assertTrue(asked.isEmpty()); assertEquals("Sprawdzę, gdy połączy się Surfshark", u.text)
        vpn(true); app.setPlaying(this, true); u.auto(); u.now(); settle(); assertTrue(asked.isEmpty()); assertEquals("Sprawdzę po zamknięciu odtwarzacza", u.text)
        // The app has its own updater with the same directory; it must not start its daily check next to the tested one.
        app.settings.updateAt = System.currentTimeMillis()
        app.setPlaying(this, false); u.wish(); repeat(20) { if (u.step != Updater.Step.READY) settle() }; assertEquals(Updater.Step.READY, u.step)
        app.setPlaying(this, true); u.install(); settle(); assertTrue("nigdy w środku oglądania", handed.isEmpty())
    }

    @Test fun badFilesDisappear() {
        fun refused(why: String) { app.settings.updateAt = 0; u.now(); settle(); assertEquals(why, u.text); assertEquals(Updater.Step.IDLE, u.step); assertFalse(File(app.cacheDir, "update").exists()) }
        val good = reply
        new = Update.Apk("pl.szybkatv", "0.9.9", 99, setOf("obcy")); refused("Plik ma inny podpis niż ta aplikacja")
        new = Update.Apk("pl.inna", "0.9.9", 99, setOf("k")); refused("Pobrany plik to inna aplikacja")
        new = Update.Apk("pl.szybkatv", "0.9.8", 98, setOf("k")); refused("Plik ma inny numer wersji niż wydanie")
        new = Update.Apk("pl.szybkatv", "0.9.9", 59, setOf("k")); refused("Pobrany plik jest starszy niż ta wersja")
        new = Update.Apk("pl.szybkatv", "0.9.9", 99, setOf("k"))
        reply = { if (it == store) Triple(200, "<!DOCTYPE html><html>".toByteArray(), "") else good(it) }; refused("Pobrany plik nie jest aplikacją")
        reply = { if (it == "$file.sha256") Triple(200, "${hash(ByteArray(3))}  szybka-tv.apk".toByteArray(), "") else good(it) }; refused("Plik ma inną sumę kontrolną niż wydanie")
        reply = { if (it == "$file.sha256") Triple(200, "${hash(body)}  inny.apk".toByteArray(), "") else good(it) }; refused("Wydanie nie ma sumy kontrolnej pliku")
        reply = { if (it == store) Triple(200, body.copyOf(900), "") else good(it) }; refused("Pobieranie się nie udało")
        asked.clear(); reply = { if (it == file) Triple(302, ByteArray(0), "https://zly.pl/a.apk") else good(it) }; refused("Pobieranie się nie udało"); assertFalse(asked.any { "zly" in it })
        reply = { Triple(404, ByteArray(0), "") }; refused("Nie ma jeszcze żadnego wydania")
        reply = { Triple(403, ByteArray(0), "") }; refused("GitHub prosi o przerwę, spróbuj później")
        reply = { Triple(200, json(tag = "v0.6.0").toByteArray(), "") }; refused("Masz najnowszą wersję")
    }

    @Test fun systemMayAskOrRefuse() {
        u.now(); settle()
        fun status(s: Int, i: Intent = Intent()) = u.result(i.putExtra(PackageInstaller.EXTRA_STATUS, s))
        status(PackageInstaller.STATUS_PENDING_USER_ACTION, Intent().putExtra(Intent.EXTRA_INTENT, Intent("pytanie")))
        assertEquals("pytanie", shadowOf(app).nextStartedActivity.action); assertEquals(Updater.Step.READY, u.step)
        status(PackageInstaller.STATUS_FAILURE_ABORTED); assertEquals("Instalacja anulowana", u.text); assertEquals("można spróbować jeszcze raz", Updater.Step.READY, u.step)
        status(PackageInstaller.STATUS_FAILURE_STORAGE); assertEquals("Za mało miejsca na urządzeniu", u.text)
        status(PackageInstaller.STATUS_SUCCESS); assertFalse(File(app.cacheDir, "update").exists())
    }
}
