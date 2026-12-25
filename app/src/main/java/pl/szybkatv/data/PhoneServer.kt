package pl.szybkatv.data

import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The TV's address in the home network and the length of its mask. */
class HomeNet(val address: InetAddress, private val prefix: Int) {
    /** Whether [other] is in the same network. */
    fun has(other: InetAddress): Boolean {
        val a = address.address; val b = other.address
        return a.size == b.size && (0 until prefix.coerceIn(0, a.size * 8)).all { n -> (a[n / 8].toInt() xor b[n / 8].toInt()) shr (7 - n % 8) and 1 == 0 }
    }

    companion object {
        /** A Wi-Fi card or a cable with a private address; the VPN tunnel has a private address too, so it is skipped. */
        fun find(): HomeNet? = try {
            // Android returns null for a moment while the VPN is disconnecting.
            NetworkInterface.getNetworkInterfaces()?.toList().orEmpty().filter { it.isUp && usable(it.name, it.isLoopback, it.isPointToPoint) }.sortedBy { !it.name.startsWith("eth") }
                .flatMap { it.interfaceAddresses }.firstOrNull { it.address is Inet4Address && it.address.isSiteLocalAddress && it.networkPrefixLength in 8..30 }
                ?.let { HomeNet(it.address, it.networkPrefixLength.toInt()) }
        } catch (e: IOException) { null } catch (e: RuntimeException) { null }

        fun usable(name: String, loop: Boolean, point: Boolean) = !loop && !point && Regex("(wlan|eth|en|wl)[a-z0-9]*").matches(name)
    }
}

/**
 * A small server for the settings page. Works only while the "Settings from the phone" screen is open, listens on an address
 * in the home network and sends nothing by itself: it only answers connections from that network.
 * Entry is given by the one-time secret from the QR code or six digits from the screen. After that it lets in one phone.
 */
class PhoneServer(private val net: HomeNet, private val site: Site, private val now: () -> Long = System::currentTimeMillis) {
    /** The page; called only for a phone that has been let in. */
    interface Site {
        /** null: there is no such page. [token] must come back in every form. */
        fun get(path: String, query: Map<String, String>, token: String): String?
        /** Returns the address the phone should go to; null: there is no such action. */
        fun post(path: String, form: Map<String, List<String>>): String?
        /** The entrance: [secret] from the QR code, or empty, and then it asks for the digits. */
        fun door(secret: String, message: String): String
        fun file(path: String): Pair<String, String>?
        /** A file to save on the phone: its name and content; only for a phone that has been let in. */
        fun download(path: String): Pair<String, String>? = null
        /** What was sent did not fit in memory; returns the address the phone should go to. */
        fun full(path: String): String = path
    }

    private val random = SecureRandom()
    private val socket = ServerSocket()
    private val open = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Socket, Boolean>())
    private val pool = ThreadPoolExecutor(0, 8, 5, TimeUnit.SECONDS, SynchronousQueue())
    private var session = ""
    private var token = ""
    private var secret = ""
    private var wrong = 0
    private var wrongAll = 0
    private var touched = now()

    /** Six digits to type; empty once a phone is in. */
    @Volatile var code = ""
        private set
    @Volatile var stopped = false
        private set
    /** Someone from the home network has already spoken to us. */
    @Volatile var seen = false
        private set
    val joined get() = synchronized(this) { session.isNotEmpty() }
    /** Where the phone goes after entering. */
    @Volatile var target = "/"

    val port: Int
    val address get() = "http://$host/"
    /** Address for the QR code. */
    val link get() = synchronized(this) { "http://$host/p/$secret" }
    private val host get() = "${net.address.hostAddress}:$port"

    init {
        socket.bind(InetSocketAddress(net.address, 0), 16)
        port = socket.localPort
        renew()
        thread(name = "phone", isDaemon = true) { listen() }
    }

    /** A new code; a phone let in earlier loses access. */
    @Synchronized fun renew() {
        session = ""; token = ""; wrong = 0
        secret = key(); code = "%06d".format(random.nextInt(1_000_000))
        touched = now()
    }

    private fun key() = ByteArray(24).also(random::nextBytes).joinToString("") { "%02x".format(it) }

    /** Call every moment: after ten minutes without activity the server closes. */
    fun tick() { if (now() - synchronized(this) { touched } >= IDLE) stop() }

    fun stop() {
        stopped = true
        code = ""
        try { socket.close() } catch (e: IOException) { }
        open.forEach { try { it.close() } catch (e: IOException) { } }
        pool.shutdownNow()
    }

    private fun listen() {
        while (!stopped) {
            val s = try { socket.accept() } catch (e: IOException) { return stop() }
            if (!net.has(s.inetAddress)) { s.close(); continue }
            open += s
            try { pool.execute { try { s.use(::serve) } catch (e: Exception) { /* no details, because they could contain typed data */ } finally { open -= s } } }
            catch (e: RejectedExecutionException) { s.close(); open -= s }
        }
    }

    // ---------- HTTP ----------

    private class Refused(val code: Int) : IOException()
    private class Request(val method: String, val path: String, val query: String, val headers: Map<String, String>, val body: String?)

    private fun read(s: Socket): Request {
        val from = s.getInputStream().buffered()
        val end = System.nanoTime() + 8_000_000_000L
        s.soTimeout = 4_000
        fun next(i: InputStream): Int { if (System.nanoTime() > end) throw Refused(408); return i.read().also { if (it < 0) throw IOException() } }
        val head = StringBuilder()
        while (!head.endsWith("\r\n\r\n")) { if (head.length >= HEAD) throw Refused(431); head.append(next(from).toChar()) }
        val lines = head.trimEnd().split("\r\n")
        val first = lines[0].split(' ')
        if (first.size != 3 || !first[1].startsWith("/")) throw Refused(400)
        val headers = HashMap<String, String>()
        for (l in lines.drop(1)) if (headers.put(l.substringBefore(':').lowercase(), l.substringAfter(':', "").trim()) != null && l.substringBefore(':').lowercase() in ONCE) throw Refused(400)
        if (first[0] != "GET" && first[0] != "POST") throw Refused(405)
        // A foreign name in Host is an attempt to get here from another page through forged DNS.
        if (headers["host"] != host) throw Refused(421)
        if ("transfer-encoding" in headers) throw Refused(400)
        var body: String? = ""
        if (first[0] == "POST") {
            if (headers["origin"] != "http://$host") throw Refused(403)
            if (headers["content-type"]?.substringBefore(';')?.trim() != "application/x-www-form-urlencoded") throw Refused(415)
            val long = first[1] == LONG && inside(headers)
            val n = headers["content-length"]?.toIntOrNull() ?: throw Refused(411)
            if (n < 0 || !long && n > BODY) throw Refused(413)
            // A big file over slow Wi-Fi takes as long as it has to, as long as something keeps coming.
            if (long) s.soTimeout = STALL
            body = body(n) { b, at, size ->
                if (long) synchronized(this) { touched = now() } else if (System.nanoTime() > end) throw Refused(408)
                from.read(b, at, size)
            }
        }
        return Request(first[0], first[1].substringBefore('?'), first[1].substringAfter('?', ""), headers, body)
    }

    /** null when it does not fit in memory; it is still read to the end, or the phone would not get the answer. */
    private fun body(n: Int, read: (ByteArray, Int, Int) -> Int): String? {
        val all = try { ByteArray(n) } catch (e: OutOfMemoryError) { null }
        val into = all ?: ByteArray(BLOCK)
        var done = 0
        while (done < n) { val got = read(into, if (all == null) 0 else done, minOf(BLOCK, n - done)); if (got < 0) throw IOException(); done += got }
        return try { all?.let { String(it, Charsets.UTF_8) } } catch (e: OutOfMemoryError) { null }
    }

    private fun serve(s: Socket) {
        val r = try { read(s) } catch (e: Refused) { return send(s, e.code, "") }
        seen = true
        site.file(r.path)?.let { (type, text) -> if (r.method == "GET") return send(s, 200, text, type) }
        val form = try { r.body?.let(::fields) } catch (e: OutOfMemoryError) { null } ?: return if (inside(r.headers)) go(s, site.full(r.path)) else send(s, 413, "")
        if (r.method == "POST" && r.path == "/join") return join(s, form)
        val inside = inside(r.headers).also { if (it && "x-poll" !in r.headers) synchronized(this) { touched = now() } }
        if (!inside) return if (r.method != "GET") send(s, 403, "") else {
            val typed = r.path.removePrefix("/p/").takeIf { r.path.startsWith("/p/") && Regex("[0-9a-f]{1,64}").matches(it) }.orEmpty()
            send(s, 200, site.door(if (joined) "" else typed, if (joined) "Inny telefon jest już połączony. Na telewizorze wybierz „Nowy kod”." else ""))
        }
        val t = synchronized(this) { token }
        if (r.method == "GET") site.download(r.path)?.let { (name, text) -> return send(s, 200, text, if (name.endsWith(".json")) "application/json" else "text/plain", "Content-Disposition: attachment; filename=\"$name\"\r\n") }
        if (r.method == "GET") return (if (r.path.startsWith("/p/")) null else site.get(r.path, fields(r.query).mapValues { it.value.first() }, t)).let { if (it == null) go(s, target) else send(s, 200, it) }
        if (!same(form["t"]?.firstOrNull().orEmpty(), t)) return send(s, 403, "")
        val to = site.post(r.path, form) ?: return send(s, 404, "")
        go(s, to)
    }

    /** The phone that has been let in. */
    private fun inside(headers: Map<String, String>): Boolean {
        val cookie = headers["cookie"].orEmpty().split(';').map { it.trim() }.firstOrNull { it.startsWith("s=") }?.substring(2).orEmpty()
        return synchronized(this) { session.isNotEmpty() && same(cookie, session) }
    }

    private fun join(s: Socket, form: Map<String, List<String>>) {
        val typed = form["code"]?.firstOrNull().orEmpty().filter { it.isDigit() }
        val scanned = form["k"]?.firstOrNull().orEmpty()
        var fresh = ""
        val message = synchronized(this) {
            when {
                session.isNotEmpty() -> "Inny telefon jest już połączony. Na telewizorze wybierz „Nowy kod”."
                code.isNotEmpty() && (same(typed, code) || same(scanned, secret)) -> {
                    session = key(); token = key(); fresh = session
                    // The code and the secret work only once.
                    code = ""; secret = key(); wrongAll = 0; touched = now()
                    ""
                }
                else -> {
                    wrongAll++
                    if (++wrong >= TRIES) { renew(); "Za dużo prób. Na telewizorze jest nowy kod." } else "Zły kod. Sprawdź cyfry na telewizorze."
                }
            }
        }
        if (fresh.isNotEmpty()) return go(s, target, "Set-Cookie: s=$fresh; Path=/; HttpOnly; SameSite=Strict\r\n")
        send(s, 403, site.door("", message))
        // Endless guessing is not allowed: after a few new codes the server closes.
        if (wrongAll >= TRIES * 4) stop()
    }

    private fun go(s: Socket, to: String, extra: String = "") = send(s, 303, "", extra = "Location: $to\r\n$extra")

    private fun send(s: Socket, code: Int, text: String, type: String = "text/html", extra: String = "") {
        val b = text.toByteArray()
        val out = s.getOutputStream()
        out.write(("HTTP/1.1 $code ${if (code < 400) "OK" else "Error"}\r\nContent-Type: $type; charset=utf-8\r\nContent-Length: ${b.size}\r\nConnection: close\r\nCache-Control: no-store\r\n" +
            "Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self'; connect-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'\r\n" +
            // With "no-referrer" the browser sends forms with "Origin: null"; "same-origin" gives nothing away outside either.
            "Referrer-Policy: same-origin\r\nX-Content-Type-Options: nosniff\r\nX-Frame-Options: DENY\r\n$extra\r\n").toByteArray())
        out.write(b); out.flush()
        // Without this, closing with an unread rest of the request would cut the answer off.
        try { s.shutdownOutput(); s.soTimeout = 300; val rest = s.getInputStream(); var n = 0; while (n++ < 64 && rest.read(ByteArray(1024)) >= 0) Unit } catch (e: IOException) { }
    }

    private fun same(a: String, b: String) = b.isNotEmpty() && MessageDigest.isEqual(a.toByteArray(), b.toByteArray())

    private fun fields(text: String): Map<String, List<String>> {
        val out = LinkedHashMap<String, MutableList<String>>()
        for (p in text.split('&')) if (p.isNotEmpty()) try { out.getOrPut(URLDecoder.decode(p.substringBefore('='), "UTF-8")) { ArrayList() } += URLDecoder.decode(p.substringAfter('=', ""), "UTF-8") } catch (e: IllegalArgumentException) { throw IOException() }
        return out
    }

    companion object {
        const val IDLE = 10 * 60_000L
        const val TRIES = 5
        private const val HEAD = 8192
        private const val BODY = 16384
        private const val BLOCK = 65536
        /** How long a big file may stand still. */
        private const val STALL = 20_000
        /** The only address without a limit: a configuration file; the device's memory decides. */
        private const val LONG = "/config"
        private val ONCE = setOf("host", "origin", "content-length", "content-type", "cookie")
    }
}
