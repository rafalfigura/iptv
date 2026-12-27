package pl.szybkatv

import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import pl.szybkatv.core.DnsPacket
import pl.szybkatv.data.Net
import pl.szybkatv.data.Tunnel
import pl.szybkatv.data.Vpn
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.URL
import java.net.UnknownHostException
import java.util.concurrent.atomic.AtomicInteger
import javax.net.SocketFactory
import kotlin.concurrent.thread

/** No real DNS knows a name in the .invalid domain, so the answer can come only from the tunnel's server. */
class TunnelTest {
    private val here = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val asked = AtomicInteger()
    private val bound = AtomicInteger()
    private val dns = DatagramSocket(InetSocketAddress(here, 0))
    private var reply: (ByteArray) -> ByteArray? = { response(it, listOf(a(127, 0, 0, 1))) }
    private val http = ServerSocket(0, 5, here)
    private val tunnel = Tunnel(listOf(InetSocketAddress(here, dns.localPort)), SocketFactory.getDefault()) { bound.incrementAndGet() }
    private val address get() = "http://lista.proba.invalid:${http.localPort}/"

    init {
        thread(isDaemon = true) {
            try { while (true) http.accept().use { c ->
                val r = c.getInputStream().bufferedReader()
                while (!r.readLine().isNullOrEmpty()) Unit
                c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 4\r\nConnection: close\r\n\r\ntak!".toByteArray())
            } } catch (e: IOException) { }
        }
        thread(isDaemon = true) {
            val p = DatagramPacket(ByteArray(600), 600)
            try { while (true) { p.length = 600; dns.receive(p); asked.incrementAndGet(); reply(p.data.copyOf(p.length))?.let { dns.send(DatagramPacket(it, it.size, p.socketAddress)) } } } catch (e: SocketException) { }
        }
    }

    @After fun stop() { dns.close(); http.close(); Net.client = { Tunnel.none.client }; Net.guard = { throw IOException() } }

    private fun a(vararg ip: Int, ttl: Int = 60) = byteArrayOf(0xC0.toByte(), 12, 0, 1, 0, 1, 0, 0, (ttl shr 8).toByte(), ttl.toByte(), 0, 4) + ByteArray(4) { ip[it].toByte() }
    private fun response(q: ByteArray, records: List<ByteArray>, flags: Int = 0x8180) =
        q.copyOf().also { it[2] = (flags shr 8).toByte(); it[3] = flags.toByte(); it[7] = records.size.toByte() } + records.fold(ByteArray(0)) { x, y -> x + y }

    @Test fun namesAreAskedOnlyThroughTheTunnel() {
        Net.guard = {}
        Net.client = { tunnel.client }
        assertEquals("tak!", Net.text(address))
        assertEquals(1, asked.get())
        assertEquals("każde gniazdo DNS jest przypięte", 1, bound.get())
        Net.text(address)
        assertEquals("drugi raz z pamięci", 1, asked.get())
    }

    @Test fun nothingLeavesAfterTheTunnelIsGone() {
        tunnel.close()
        for (u in listOf(address, "http://127.0.0.1:${http.localPort}/")) try {
            tunnel.client.newCall(Request.Builder().url(u).build()).execute(); fail(u)
        } catch (e: Vpn.Blocked) { }
        try { Tunnel.none.client.newCall(Request.Builder().url(address).build()).execute(); fail() } catch (e: Vpn.Blocked) { }
        assertEquals(0, asked.get())
    }

    /** When a socket cannot be bound, the question does not go out. */
    @Test fun unboundSocketSendsNothing() {
        val t = Tunnel(listOf(InetSocketAddress(here, dns.localPort)), SocketFactory.getDefault()) { throw SocketException("EPERM") }
        try { t.resolve("lista.proba.invalid"); fail() } catch (e: UnknownHostException) { }
        assertEquals(0, asked.get())
    }

    @Test fun plainUrlConnectionsAreRefused() {
        Tunnel.forbidOthers()
        try { URL("http://127.0.0.1:${http.localPort}/").openConnection(); fail() }
        // Another test may have already set the refusal with its own class loading, so the name counts.
        catch (e: IOException) { assertEquals("Blocked", e.javaClass.simpleName) }
        assertTrue(File("build.gradle.kts").toURI().toURL().openStream().use { it.read() } > 0)
    }

    @Test fun missingName() {
        reply = { response(it, emptyList(), 0x8183) }
        try { tunnel.resolve("lista.proba.invalid"); fail() } catch (e: UnknownHostException) { assertTrue("bez nazwy serwera", "proba" !in e.message.orEmpty()) }
        assertEquals("bez powtarzania", 1, asked.get())
    }

    @Test fun lostQuestionIsRepeated() {
        reply = { if (asked.get() == 1) null else response(it, listOf(a(10, 0, 0, 7))) }
        assertEquals("10.0.0.7", tunnel.resolve("lista.proba.invalid")[0].hostAddress)
    }

    @Test fun longAnswerComesByTcp() {
        reply = { response(it, emptyList(), 0x8380) }
        val s = ServerSocket(dns.localPort, 1, here)
        thread { s.accept().use { c ->
            val i = DataInputStream(c.getInputStream()); val q = ByteArray(i.readUnsignedShort()); i.readFully(q)
            val r = response(q, List(3) { a(10, 0, 0, it) }); c.getOutputStream().write(byteArrayOf((r.size shr 8).toByte(), r.size.toByte()) + r)
        } }
        s.use { assertEquals(3, tunnel.resolve("lista.proba.invalid").size) }
    }

    @Test fun packets() {
        val q = DnsPacket.query(0x1234, "my.surfshark.com")
        assertEquals("tyle, co zmierzone 62 bajty bez nagłówków IP i UDP", 62 - 28, q.size)
        val cname = byteArrayOf(0xC0.toByte(), 12, 0, 5, 0, 1, 0, 0, 0, 9, 0, 2, 0xC0.toByte(), 12)
        val r = response(q, listOf(cname, a(1, 2, 3, 4, ttl = 300), a(1, 2, 3, 5, ttl = 40)))
        val x = DnsPacket.answer(r, r.size, q)!!
        assertEquals(listOf("1.2.3.4", "1.2.3.5"), x.addresses.map { InetAddress.getByAddress(it).hostAddress })
        assertEquals(40, x.ttl)
        assertNull("inny numer", DnsPacket.answer(r, r.size, DnsPacket.query(0x1235, "my.surfshark.com")))
        assertNull("inna nazwa", DnsPacket.answer(r, r.size, DnsPacket.query(0x1234, "mx.surfshark.com")))
        for (n in 0 until r.size) try { DnsPacket.answer(r, n, q) } catch (e: IOException) { }
    }

    @Test fun headersFromLists() = assertEquals("VLC/3.0", Net.header("VLC/3.0\u0142\n "))

    /** Every new place that reaches the network bypassing [Tunnel] breaks this test. */
    @Test fun codeHasNoOtherWayOut() {
        val other = Regex("""java\.net\.(?!URLEncoder|URLDecoder|URI$)|openConnection|openStream|InetAddress|HttpURLConnection|HttpsURLConnection|DefaultHttpDataSource|DefaultDataSource|MediaPlayer|WebView|DownloadManager|DnsResolver|getAllByName|socketFactory|SocketChannel|OkHttpClient\s*\(|OkHttpClient\.Builder""")
        // Health only recognises the kind of error, and Line counts the sockets it takes from the tunnel.
        val allowed = mapOf("Tunnel.kt" to Regex(""), "Health.kt" to Regex("""java\.net\.UnknownHostException ->"""),
            // The error history recognises kinds of errors as well.
            "Errors.kt" to Regex("""it is java\.net\.(UnknownHost|Connect)Exception|last is java\.net\.SocketTimeoutException \|\| last is java\.net\.SocketException"""),
            // These only name kinds of errors, and Meter is told about connections that Line has already made.
            "Causes.kt" to Regex("""^import java\.net\.(ConnectException|UnknownHostException)$"""),
            "Meter.kt" to Regex("""^import java\.net\.(InetAddress|InetSocketAddress|Proxy|SocketException|SocketTimeoutException)$|override fun dnsEnd\("""),
            // The phone page only accepts connections from the home network; below, the test makes sure it opens none itself.
            "PhoneServer.kt" to Regex("""^import java\.net\.(Inet4Address|InetAddress|InetSocketAddress|NetworkInterface|ServerSocket|Socket)$|class HomeNet\(val address: InetAddress|fun has\(other: InetAddress\)"""),
            "Line.kt" to Regex("""^import java\.net\.(InetAddress|Socket)$|\.socketFactory\(Sockets\(now\)\)|from\.socketFactory\.createSocket\(\)|= throw UnsupportedOperationException\(\)$"""))
        val code = File("src/main/java").walk().filter { it.extension == "kt" }.toList()
        assertTrue("nie ma czego sprawdzać", code.size > 40)
        val bad = code.flatMap { f ->
            f.readLines().withIndex().filter { (_, l) -> other.containsMatchIn(l) && allowed[f.name]?.containsMatchIn(l) != true }
                .map { (n, l) -> "${f.name}:${n + 1} ${l.trim()}" }
        }
        assertTrue(bad.joinToString("\n"), bad.isEmpty())
        val server = code.first { it.name == "PhoneServer.kt" }.readText()
        assertTrue("serwer nie łączy się nigdzie sam", !Regex("""(?<!Server)Socket\(\)|\.connect\(|getByName|DatagramSocket""").containsMatchIn(server))
    }
}
