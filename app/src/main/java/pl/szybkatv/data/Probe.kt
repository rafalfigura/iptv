package pl.szybkatv.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import okhttp3.ConnectionPool
import okhttp3.Request
import pl.szybkatv.App
import pl.szybkatv.core.HomeLink
import pl.szybkatv.core.Pulse
import pl.szybkatv.core.Secured
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Does the internet work, regardless of the account's server? Asks servers that the app talks to anyway, always through Surfshark.
 * The account's server is never asked here, because the account may allow a single connection.
 */
class Probe(private val app: App) {
    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "probe").apply { isDaemon = true } }
    private var last: Pulse? = null
    private var lastAt = 0L

    /** [done] comes on the main thread. */
    fun ask(done: (Pulse) -> Unit) = thread.execute {
        // Several errors at once are one event.
        val p = last?.takeIf { System.nanoTime() - lastAt < 2_000_000_000L } ?: now().also { last = it; lastAt = System.nanoTime() }
        app.ui { done(p) }
    }

    /** Off the main thread; takes at most about 10 seconds. */
    fun now(): Pulse {
        if (!app.vpn.connected) return Pulse(-1, false, home())
        for (place in PLACES) {
            val from = System.nanoTime()
            try { question(place); return Pulse((System.nanoTime() - from) / 1_000_000, true, home()) } catch (e: Exception) { }
        }
        return Pulse(-1, app.vpn.connected, home())
    }

    /** Any answer will do, also a refusal; replaced in tests. */
    internal var question: (String) -> Unit = { place ->
        // Always a new connection: an old one could hang after a short break that is already over.
        app.vpn.client.newBuilder().connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS)).followRedirects(false)
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(4, TimeUnit.SECONDS).callTimeout(5, TimeUnit.SECONDS).build()
            .newCall(Request.Builder().url(place).head().header("User-Agent", Net.DEFAULT_UA).build()).execute().close()
    }

    @Suppress("DEPRECATION")
    fun home(): HomeLink = try {
        val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val all = cm.allNetworks.mapNotNull(cm::getNetworkCapabilities)
            .filter { !it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) }
        if (all.isEmpty()) HomeLink.NONE else if (all.any { it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }) HomeLink.OK else HomeLink.NO_INTERNET
    } catch (e: RuntimeException) { HomeLink.UNKNOWN }

    private companion object { val PLACES = listOf(Secured.URL, "https://api.themoviedb.org/3") }
}
