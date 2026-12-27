package pl.szybkatv.data

import android.net.Network
import okhttp3.ConnectionPool
import okhttp3.ConnectionSpec
import okhttp3.Dispatcher
import okhttp3.Dns
import okhttp3.OkHttpClient
import pl.szybkatv.R
import pl.szybkatv.core.DnsPacket
import java.io.DataInputStream
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.IDN
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLConnection
import java.net.URLStreamHandler
import java.net.UnknownHostException
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.net.SocketFactory
import pl.szybkatv.tr

/**
 * The app's only way to the network: sockets bound to the tunnel and its own DNS questions through the same kind of sockets.
 *
 * It does not use the system DNS at all. When the tunnel changes, Android may send such a question over the ordinary link,
 * while a socket bound to a network that no longer exists cannot be opened.
 */
class Tunnel(private val servers: List<InetSocketAddress>, private val sockets: SocketFactory, private val bind: (DatagramSocket) -> Unit) {
    constructor(n: Network, servers: List<InetAddress>) : this(servers.map { InetSocketAddress(it, 53) }, n.socketFactory, n::bindSocket)

    private class Known(val addresses: List<InetAddress>, val until: Long)

    private val known = ConcurrentHashMap<String, Known>()
    private val random = SecureRandom()
    @Volatile private var closed = false

    val client: OkHttpClient = OkHttpClient.Builder()
        .dns(object : Dns { override fun lookup(hostname: String) = resolve(hostname) })
        .socketFactory(object : SocketFactory() {
            override fun createSocket(): Socket { check(); return sockets.createSocket() }
            override fun createSocket(h: String, p: Int): Socket = throw UnsupportedOperationException()
            override fun createSocket(h: String, p: Int, l: InetAddress, lp: Int): Socket = throw UnsupportedOperationException()
            override fun createSocket(h: InetAddress, p: Int): Socket = createSocket().apply { connect(InetSocketAddress(h, p)) }
            override fun createSocket(h: InetAddress, p: Int, l: InetAddress, lp: Int): Socket = throw UnsupportedOperationException()
        })
        .proxy(Proxy.NO_PROXY)
        .connectionPool(ConnectionPool())
        .dispatcher(Dispatcher())
        .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS, ConnectionSpec.COMPATIBLE_TLS, ConnectionSpec.CLEARTEXT))
        .build()

    private fun check() { if (closed) throw Vpn.Blocked(tr(R.string.vpn_blocked)) }

    /** DNS answered that there is no such server. */
    class Nameless : UnknownHostException(tr(R.string.no_such_server))

    /** Breaks everything that went through this tunnel. */
    fun close() {
        closed = true
        // New connections are already refused; breaking the old ones must not stop halfway.
        try { client.dispatcher.cancelAll() } catch (e: RuntimeException) { }
        try { client.connectionPool.evictAll() } catch (e: RuntimeException) { }
    }

    fun resolve(host: String): List<InetAddress> {
        check()
        literal(host)?.let { return listOf(it) }
        val name = try { IDN.toASCII(host).lowercase() } catch (e: IllegalArgumentException) { throw UnknownHostException(tr(R.string.bad_server_address)) }
        known[name]?.takeIf { it.until > System.nanoTime() }?.let { return it.addresses }
        val question = DnsPacket.query(random.nextInt(1 shl 16), name)
        var missing = false
        ask@ for (wait in TIMEOUTS_MS) for (server in servers) {
            check()
            val a = try { udp(question, server, wait).let { if (it.truncated) tcp(question, server, wait) else it } } catch (e: Vpn.Blocked) { throw e } catch (e: IOException) { continue }
            if (a.addresses.isNotEmpty()) {
                val list = a.addresses.map { InetAddress.getByAddress(host, it) }
                known[name] = Known(list, System.nanoTime() + a.ttl.coerceIn(30, 600) * 1_000_000_000L)
                return list
            }
            if (a.code == 0 || a.code == 3) { missing = true; break@ask }
        }
        // Without the server name, because this text may go to the log.
        throw if (missing) Nameless() else UnknownHostException(tr(R.string.dns_silent))
    }

    private fun udp(question: ByteArray, server: InetSocketAddress, wait: Int): DnsPacket.Answer = DatagramSocket().use { s ->
        bind(s)
        s.connect(server)
        s.send(DatagramPacket(question, question.size))
        val end = System.nanoTime() + wait * 1_000_000L
        val p = DatagramPacket(ByteArray(4096), 4096)
        while (true) {
            val left = ((end - System.nanoTime()) / 1_000_000).toInt()
            if (left <= 0) throw SocketTimeoutException()
            s.soTimeout = left
            p.length = 4096
            s.receive(p)
            DnsPacket.answer(p.data, p.length, question)?.let { return it }
        }
        @Suppress("UNREACHABLE_CODE") throw SocketTimeoutException()
    }

    private fun tcp(question: ByteArray, server: InetSocketAddress, wait: Int): DnsPacket.Answer = sockets.createSocket().use { s ->
        s.soTimeout = wait
        s.connect(server, wait)
        s.getOutputStream().write(byteArrayOf((question.size shr 8).toByte(), question.size.toByte()) + question)
        val i = DataInputStream(s.getInputStream())
        val b = ByteArray(i.readUnsignedShort())
        i.readFully(b)
        DnsPacket.answer(b, b.size, question)?.takeIf { !it.truncated } ?: throw IOException(tr(R.string.dns_wrong))
    }

    companion object {
        private val TIMEOUTS_MS = intArrayOf(1_500, 3_000)
        private val V4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")

        /** An address written in digits; turning it into [InetAddress] asks nobody. */
        private fun literal(host: String): InetAddress? {
            if (':' in host) return InetAddress.getByName(host)
            if (!V4.matches(host)) return null
            val b = host.split('.').map { it.toInt() }
            if (b.any { it > 255 }) throw UnknownHostException(tr(R.string.bad_server_address))
            return InetAddress.getByAddress(ByteArray(4) { b[it].toByte() })
        }

        /** Connections that do not exist: when there is no tunnel, every attempt ends with a refusal. */
        val none = Tunnel(emptyList(), SocketFactory.getDefault()) { throw Vpn.Blocked(tr(R.string.vpn_blocked)) }.apply { close() }

        /** A plain [URL.openConnection] goes around the tunnel, so it is refused in the whole process, libraries included. */
        fun forbidOthers() = try {
            URL.setURLStreamHandlerFactory { protocol -> if (protocol == "http" || protocol == "https") Refuse else null }
        } catch (e: Error) {
            // This can be set once per process; a second time happens only in tests.
        }

        private object Refuse : URLStreamHandler() {
            override fun openConnection(u: URL): URLConnection = throw Vpn.Blocked(tr(R.string.outside_tunnel))
            override fun openConnection(u: URL, p: Proxy): URLConnection = openConnection(u)
        }
    }
}
