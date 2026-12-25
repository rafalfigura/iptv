package pl.szybkatv

import android.os.Looper
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import pl.szybkatv.core.Kind
import pl.szybkatv.data.Net
import pl.szybkatv.data.Tmdb
import pl.szybkatv.data.Vpn
import pl.szybkatv.ui.Options
import java.util.concurrent.CopyOnWriteArrayList

/** The TMDB key: both kinds, the check on saving and that it leaks nowhere. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = App::class)
class TmdbKeyTest {
    private val app = RuntimeEnvironment.getApplication() as App
    private val asked = CopyOnWriteArrayList<Request>()
    private var code = 200
    private var to = ""
    private val short = "0123456789abcdef".repeat(2)
    private val long = "eyJhbGciOiJ.eyJhdWQiOiJ.podpis_testowy-1"
    private val options = Options(app)
    private fun key() = options.find("tmdb")!!
    private fun settle() = repeat(10) { Thread.sleep(25); shadowOf(Looper.getMainLooper()).idle() }

    @Before fun start() {
        val client = OkHttpClient.Builder().addInterceptor(Interceptor { c ->
            asked += c.request()
            Response.Builder().request(c.request()).protocol(Protocol.HTTP_1_1).code(code).message("x").apply { if (to.isNotEmpty()) header("Location", to) }
                .body("""{"results":[{"id":1,"title":"Film","release_date":"2001-01-01","poster_path":"/a.jpg"}],"dopisane":"żeby odpowiedź nie była pusta"}""".toResponseBody("application/json".toMediaType())).build()
        }).build()
        Net.client = { client }; Net.halted = false
        Vpn::class.java.getDeclaredField("state").apply { isAccessible = true }.set(app.vpn, Vpn.State.CONFIRMED)
        app.tmdb.use(""); app.tmdb.clear()
    }

    @Test fun bothKindsGoTheRightWay() {
        assertEquals("brak", key().value()); assertNull(app.tmdb.find(Kind.MOVIE, "Film", 2001)); assertTrue("bez klucza cisza", asked.isEmpty())
        key().set("  Bearer $long\n "); settle()
        assertEquals("zapisany, działa", key().value()); assertEquals(long, app.settings.tmdbToken)
        assertEquals("Bearer $long", asked.last().header("Authorization")); assertFalse(long in asked.last().url.toString())
        key().set(short.uppercase()); settle()
        assertEquals(short.uppercase(), asked.last().url.queryParameter("api_key")); assertNull(asked.last().header("Authorization"))
        assertEquals(1, app.tmdb.find(Kind.MOVIE, "Film", 2001)?.first)
        assertTrue(asked.all { it.url.host == "api.themoviedb.org" && it.url.isHttps })
        // The key is not in file names, cache content or the log.
        val files = app.cacheDir.walk().filter { it.isFile }.toList(); assertTrue(files.isNotEmpty())
        for (k in listOf(short, short.uppercase(), long)) {
            assertEquals(emptyList<String>(), files.filter { k in it.path || k in it.readText(Charsets.ISO_8859_1) }.map { it.path }); assertEquals(emptyList<String>(), ShadowLog.getLogs().filter { k in it.msg.orEmpty() || k in it.throwable?.stackTraceToString().orEmpty() }.map { it.tag + it.msg })
        }
        assertFalse("api_key" in Tmdb.key("/x", mapOf("a" to "b")))
    }

    @Test fun rejectedKeyIsNotSavedAndDoesNotLoop() {
        code = 401
        key().set(short); settle(); assertEquals("odrzucony przez TMDB, nie zapisano", key().value()); assertEquals("", app.settings.tmdbToken)
        // A key that stopped working: one question and silence.
        app.tmdb.use(long); asked.clear()
        repeat(5) { app.tmdb.find(Kind.MOVIE, "Film $it", 2001) }
        assertEquals(1, asked.size); assertFalse(app.tmdb.enabled); assertEquals("nie działa", Options(app).find("tmdb")!!.value()); assertEquals("klucz zostaje", long, app.settings.tmdbToken)
    }

    @Test fun uncheckedKeyIsSaved() {
        code = 500; key().set(long); settle(); assertEquals("zapisany, nie udało się sprawdzić", key().value()); assertEquals(long, app.settings.tmdbToken)
        assertEquals("To nie wygląda na klucz TMDB", key().set("haslo")); assertEquals(long, app.settings.tmdbToken)
        key().set(""); assertEquals("brak", key().value())
    }

    @Test fun keyNeverFollowsARedirect() {
        code = 302; to = "https://zly.example/"
        for (k in listOf(short, long)) { asked.clear(); key().set(k); settle(); assertEquals(listOf("api.themoviedb.org"), asked.map { it.url.host }) }
    }

    @Test fun oldTokenStays() { app.settings.tmdbToken = "dawny-token"; assertTrue(app.tmdb.enabled); assertEquals("zapisany", key().value()); app.tmdb.find(Kind.MOVIE, "Film", 2001); assertEquals("Bearer dawny-token", asked.last().header("Authorization")) }
}
