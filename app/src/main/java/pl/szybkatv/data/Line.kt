package pl.szybkatv.data

import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import pl.szybkatv.R
import pl.szybkatv.tr

/** How many connections the account has and how many of them are in use. */
class Account(val active: Int, val max: Int, val status: String = "", /** Expiry in ms; 0 = no date. */ val until: Long = 0) {
    val full get() = active >= max

    companion object {
        /** Without a given limit it is safer to assume one connection. */
        fun of(user: JSONObject) = Account(user.optString("active_cons").toIntOrNull() ?: 0, user.optString("max_connections").toIntOrNull()?.takeIf { it > 0 } ?: 1,
            user.optString("status"), (user.optString("exp_date").toLongOrNull() ?: 0) * 1000)

        /** A single question about the account; only when the stream is closed. */
        fun load(s: Source): Account? = JSONObject(Net.text(s.login.api(), s.userAgent)).optJSONObject("user_info")?.let(::of)

        /** Codes by which servers directly report the connection limit. */
        fun limitCode(code: Int?) = code == 429 || code == 456 || code == 458 || code == 509
        /** Codes that may mean the limit, but also plain lack of access to a channel. */
        fun refusal(code: Int?) = limitCode(code) || code == 401 || code == 403
    }
}

/**
 * The only place the player gets connections from. Watches the sockets themselves: a new stream
 * may open its own only when the previous one's sockets are closed and the account is within its limit.
 */
class Line(/** Measures what goes through these connections. */ private val meter: Meter? = null, private val client: () -> OkHttpClient) {
    private val lock = Any()
    private var current: Stream? = null
    /** When the account's stream was last closed ([System.nanoTime]); the server may notice it with a delay. */
    @Volatile private var closedAt: Long? = null

    fun closedWithin(ms: Long) = closedAt?.let { System.nanoTime() - it < ms * 1_000_000 } == true

    /** Closes the previous stream and starts a new one; [host] is the account server, or null when the playlist has no account. */
    fun open(host: String?, limit: Int): Stream = synchronized(lock) {
        current?.close()
        Net.reserved = host
        Stream(host, if (host == null) Int.MAX_VALUE else maxOf(1, limit)).also { current = it }
    }

    inner class Stream internal constructor(private val host: String?, private val limit: Int) : Call.Factory {
        private val sockets = ArrayList<Socket>()
        @Volatile private var closed = false
        private var used = false
        private var base: OkHttpClient? = null
        private var own: OkHttpClient? = null

        override fun newCall(request: Request): Call = synchronized(lock) {
            val now = client()
            if (now !== base) {
                base = now
                own = now.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
                    .socketFactory(Sockets(now))
                    // The account keeps no idle connections, because they would use up its limit.
                    .connectionPool(if (host == null) ConnectionPool() else ConnectionPool(0, 1, TimeUnit.SECONDS))
                    .apply { meter?.let { m -> eventListener(m.steps).addInterceptor(m.interceptor { closed }) } }.build()
            }
            own!!.newCall(request)
        }

        /** Breaks the present connections; the next one may be opened. */
        fun cut() = synchronized(lock) { breakAll() }

        private fun breakAll() {
            for (s in sockets) try { s.close() } catch (_: IOException) {}
            sockets.clear()
        }

        /** Breaks sockets at once, also while connecting; may be called from the main thread. */
        fun close() = synchronized(lock) {
            if (closed) return@synchronized
            closed = true
            breakAll()
            if (host != null && used) closedAt = System.nanoTime()
            if (current === this) { current = null; Net.reserved = null }
        }

        private inner class Sockets(private val from: OkHttpClient) : SocketFactory() {
            override fun createSocket(): Socket {
                val first = synchronized(lock) { !used.also { used = true } }
                // Questions about the account may have left an idle connection to the same server.
                if (first && host != null) from.connectionPool.evictAll()
                val end = System.nanoTime() + 10_000_000_000L
                while (true) {
                    synchronized(lock) {
                        if (closed) throw IOException(tr(R.string.stream_closed))
                        sockets.removeAll { it.isClosed }
                        if (sockets.size < limit) return from.socketFactory.createSocket().also { sockets += it }
                    }
                    if (System.nanoTime() > end) throw IOException(tr(R.string.line_not_closed))
                    try { Thread.sleep(10) } catch (e: InterruptedException) { Thread.currentThread().interrupt(); throw InterruptedIOException() }
                }
            }
            override fun createSocket(h: String, p: Int): Socket = throw UnsupportedOperationException()
            override fun createSocket(h: String, p: Int, l: InetAddress, lp: Int): Socket = throw UnsupportedOperationException()
            override fun createSocket(h: InetAddress, p: Int): Socket = throw UnsupportedOperationException()
            override fun createSocket(h: InetAddress, p: Int, l: InetAddress, lp: Int): Socket = throw UnsupportedOperationException()
        }
    }
}
