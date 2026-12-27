package pl.szybkatv.data

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.SystemClock
import okhttp3.OkHttpClient
import okhttp3.Request
import pl.szybkatv.core.Secured
import pl.szybkatv.R
import pl.szybkatv.tr
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Makes sure that the app connects to the network only through Surfshark.
 *
 * [require] refuses every connection until there is a tunnel, and the whole process is bound to the VPN network.
 * After the tunnel breaks, the binding stays, so sockets stop working instead of silently moving
 * to the ordinary link. Connections and name questions are made only by [Tunnel]. In addition, Surfshark is asked whether the public address of the tunnel belongs to it.
 */
class Vpn(private val context: Context, private val onChange: () -> Unit) {
    class Blocked(message: String) : IOException(message)

    enum class State { CONFIRMED, UNCONFIRMED, CHECKING, NOT_SURFSHARK, DISCONNECTED, NOT_INSTALLED, OTHER_VPN }

    /** Result of the question about the public address; concerns only the current network. */
    private enum class Verdict { PENDING, YES, NO, UNKNOWN }

    /** Where the TV is visible from on the internet, according to the same question that confirms Surfshark. In memory only. */
    class Place(val ip: String, private val code: String, val city: String) { val country get() = Secured.named(code) }
    @Volatile var place: Place? = null
        private set
    /** When the current VPN network appeared. If it was already up before the app started, only "at least since" is known. */
    @Volatile var since = 0L
        private set
    @Volatile var sinceExact = false
        private set
    private val born = SystemClock.elapsedRealtime()

    private val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val checks = Executors.newScheduledThreadPool(2)

    private var network: Network? = null
    /** Exists only once the VPN network is ready. */
    @Volatile private var tunnel: Tunnel? = null
    private var capable = false
    private var link: LinkProperties? = null
    private var verdict = Verdict.PENDING
    /** Grows with every tunnel change; answers with an older number are ignored. */
    private var generation = 0
    private var checking = false
    private var lastCheck = 0L
    /** Opens when the first check of the current network ends or the network changes. */
    @Volatile private var decided = CountDownLatch(1)

    @Volatile var state = State.DISCONNECTED
        private set
    /** Whether connecting is allowed. */
    val connected get() = state == State.CONFIRMED || state == State.UNCONFIRMED

    /** Whether any screen of the app is visible; without it there are no periodic questions. */
    @Volatile var visible = false
        set(on) {
            field = on
            if (on) recheck()
        }

    fun start() {
        state = evaluate()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        cm.registerNetworkCallback(request, object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                update(n)
                // Since Android 8 both states arrive by themselves right afterwards.
                if (Build.VERSION.SDK_INT < 26) ready(n, cm.getNetworkCapabilities(n), cm.getLinkProperties(n))
            }
            override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) = safely(n) { ready(n, c = c) }
            override fun onLinkPropertiesChanged(n: Network, l: LinkProperties) = safely(n) { ready(n, l = l) }
            override fun onLost(n: Network) { if (isCurrent(n)) update(null) }
        })
        checks.scheduleWithFixedDelay({ if (visible) recheck() }, 1, 1, TimeUnit.MINUTES)
    }

    @Synchronized private fun isCurrent(n: Network) = n == network

    /** The system calls this on its own thread, where an exception would close the app. What failed counts as no connection. */
    private fun safely(n: Network, act: () -> Unit) {
        try { act() } catch (e: RuntimeException) { if (isCurrent(n)) update(null) }
    }

    @Synchronized
    private fun update(n: Network?) {
        val old = tunnel
        tunnel = null
        old?.close()
        // Without a bound network nothing connects, so a failure here can only close the way out.
        network = try { if (n != null && cm.bindProcessToNetwork(n)) n else null } catch (e: RuntimeException) { null }
        capable = false
        link = null
        place = null
        since = if (network != null) System.currentTimeMillis() else 0
        sinceExact = SystemClock.elapsedRealtime() - born > 3_000
        generation++
        verdict = Verdict.PENDING
        checking = false
        val previous = decided
        decided = CountDownLatch(1)
        state = evaluate()
        previous.countDown()
        onChange()
    }

    /** Asks nothing until the system has validated the network and given its DNS servers. */
    @Synchronized
    private fun ready(n: Network, c: NetworkCapabilities? = null, l: LinkProperties? = null) {
        if (n != network) return
        if (c != null) capable = c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
            (Build.VERSION.SDK_INT < 29 || c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))
        val before = link?.dnsServers
        if (l != null) link = l
        val servers = link?.dnsServers.orEmpty()
        if (!capable || servers.isEmpty() || link?.interfaceName == null) return
        val old = tunnel
        if (old != null && before == servers) return
        tunnel = Tunnel(n, servers)
        old?.close()
        // The same network with other servers can already be in another country.
        if (old != null) { place = null; generation++; checking = false; begin(); onChange(); return }
        if (state == State.CHECKING && !checking) begin()
    }

    /** Asks again after 5 minutes, and when Surfshark is not confirmed, at every opportunity. */
    @Synchronized
    private fun recheck() {
        if (tunnel == null || checking) return
        if (verdict == Verdict.YES && SystemClock.elapsedRealtime() - lastCheck < PERIOD_MS) return
        begin()
    }

    @Synchronized
    private fun begin() {
        checking = true
        val t = tunnel ?: return
        val g = generation
        checks.execute { attempt(t, g, 1) }
    }

    private fun attempt(t: Tunnel, g: Int, number: Int) {
        if (!isFresh(g)) return
        val (answer, seen) = ask(t)
        val last = answer == true || number == ATTEMPTS
        synchronized(this) {
            if (g != generation) return
            val before = state; val country = place?.country
            if (seen != null) place = seen
            when {
                answer == true -> settle(Verdict.YES)
                // A refusal blocks at once; the next attempt can still take it back.
                answer == false -> settle(Verdict.NO)
                // No answer does not lift an earlier refusal.
                last && verdict != Verdict.NO -> settle(Verdict.UNKNOWN)
            }
            if (state == before && place?.country != country) onChange()
            if (last) { checking = false; lastCheck = SystemClock.elapsedRealtime() }
        }
        if (!last) checks.schedule({ attempt(t, g, number + 1) }, PAUSE_S, TimeUnit.SECONDS)
    }

    @Synchronized private fun isFresh(g: Int) = g == generation

    /** Called with the lock held. */
    private fun settle(v: Verdict) {
        verdict = v
        val before = state
        state = evaluate()
        decided.countDown()
        if (state != before) onChange()
    }

    /** The answer of the Surfshark server; replaced in tests. */
    internal var question: (Tunnel) -> String? = { t ->
        val c = t.client.newBuilder().followRedirects(false)
            .connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS).readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
        c.newCall(Request.Builder().url(Secured.URL).header("User-Agent", Net.DEFAULT_UA).header("Cache-Control", "no-cache").build())
            .execute().use { r -> if (r.code == 200) r.body!!.string() else null }
    }

    /**
     * Whether Surfshark takes over the addresses of the home network. Then answers to the phone go into the tunnel and get lost,
     * and an app cannot go around it, nor should it: only the "Discover on LAN" switch in Surfshark changes that.
     */
    @Synchronized fun hides(home: HomeNet): Boolean {
        val r = link?.routes.orEmpty().filter { it.matches(home.address) }.maxByOrNull { it.destination.prefixLength } ?: return false
        return Build.VERSION.SDK_INT < 33 || r.type == android.net.RouteInfo.RTN_UNICAST
    }

    /** Always through the VPN network; null when there is no unambiguous answer. */
    private fun ask(t: Tunnel): Pair<Boolean?, Place?> = try {
        question(t)?.let { Secured.parse(it) to Place(Secured.text(it, "ip"), Secured.text(it, "countryCode"), Secured.text(it, "city")) } ?: (null to null)
    } catch (e: IOException) {
        null to null
    } catch (e: RuntimeException) {
        null to null
    }

    /** Client of the current tunnel; without a tunnel, one that refuses every connection. */
    val client: OkHttpClient get() = (tunnel ?: Tunnel.none).client

    /**
     * Android does not tell an ordinary app who set up the tunnel, so another condition is
     * that Surfshark is the only VPN app on the device.
     */
    private fun evaluate(): State {
        val apps = context.packageManager.queryIntentServices(Intent("android.net.VpnService"), 0)
            .map { it.serviceInfo.packageName }.toSet()
        return when {
            SURFSHARK !in apps -> State.NOT_INSTALLED
            network == null -> State.DISCONNECTED
            apps.size > 1 -> State.OTHER_VPN
            else -> when (verdict) {
                Verdict.PENDING -> State.CHECKING
                Verdict.YES -> State.CONFIRMED
                Verdict.NO -> State.NOT_SURFSHARK
                Verdict.UNKNOWN -> State.UNCONFIRMED
            }
        }
    }

    /** Call off the main thread: during the first check it waits for its result. */
    fun require() {
        val deadline = SystemClock.elapsedRealtime() + WAIT_MS
        while (state == State.CHECKING) {
            val gate = decided
            if (state != State.CHECKING) break
            val left = deadline - SystemClock.elapsedRealtime()
            if (left <= 0) break
            try { gate.await(left, TimeUnit.MILLISECONDS) } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw InterruptedIOException(tr(R.string.vpn_wait_stopped))
            }
        }
        if (!connected) throw Blocked(tr(R.string.vpn_blocked))
    }

    fun launchIntent(): Intent? = context.packageManager.run {
        getLeanbackLaunchIntentForPackage(SURFSHARK) ?: getLaunchIntentForPackage(SURFSHARK)
    }

    companion object {
        const val SURFSHARK = "com.surfshark.vpnclient.android"
        private const val TIMEOUT_MS = 8_000L
        private const val ATTEMPTS = 3
        private const val PAUSE_S = 3L
        private const val PERIOD_MS = 5 * 60_000L
        private const val WAIT_MS = 60_000L
    }
}
