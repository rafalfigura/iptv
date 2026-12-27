package pl.szybkatv.data

import okhttp3.Call
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.ForwardingSource
import okio.buffer
import pl.szybkatv.R
import pl.szybkatv.core.Traffic
import java.io.IOException
import java.io.InterruptedIOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import pl.szybkatv.tr

/** How long each step of the player's last connection took. Written by the loading threads. */
class Steps : EventListener() {
    @Volatile private var dnsFrom = 0L
    @Volatile private var dns = -1L
    @Volatile private var connectFrom = 0L
    @Volatile private var connect = -1L
    @Volatile private var askedAt = 0L
    @Volatile private var answer = -1L
    private fun since(t: Long) = (System.nanoTime() - t) / 1_000_000

    override fun callStart(call: Call) { dns = -1; connect = -1; answer = -1; dnsFrom = 0; connectFrom = 0; askedAt = 0 }
    override fun dnsStart(call: Call, domainName: String) { dnsFrom = System.nanoTime() }
    override fun dnsEnd(call: Call, domainName: String, inetAddressList: List<InetAddress>) { dns = since(dnsFrom) }
    override fun connectStart(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy) { connectFrom = System.nanoTime() }
    override fun connectEnd(call: Call, inetSocketAddress: InetSocketAddress, proxy: Proxy, protocol: Protocol?) { connect = since(connectFrom) }
    override fun requestHeadersEnd(call: Call, request: Request) { askedAt = System.nanoTime() }
    override fun responseHeadersEnd(call: Call, response: Response) { answer = since(askedAt) }

    /** One line for the technical details; empty before the first connection. */
    fun text(): String {
        if (dnsFrom == 0L && connectFrom == 0L) return ""
        val steps = arrayListOf("DNS " + if (dns >= 0) "$dns ms" else tr(R.string.no_answer))
        if (connectFrom > 0) steps += tr(R.string.step_connect) + if (connect >= 0) tr(R.string.step_after, connect) else tr(R.string.step_failed)
        if (askedAt > 0) steps += tr(R.string.step_answer) + if (answer >= 0) tr(R.string.step_after, answer) else tr(R.string.did_not_come)
        return tr(R.string.step_server) + steps.joinToString(", ")
    }
}

/**
 * Measures the stream at the connection itself, so it sees the network also when the player still has a supply of data.
 * Called by the loading threads.
 */
class Meter {
    val steps = Steps()
    /** All bytes of the streams since the app started. */
    val bytes = AtomicLong()
    private val pending = AtomicInteger()
    /** Whether somebody is waiting for the server right now. A paused download with a full supply does not wait. */
    val waiting get() = pending.get() > 0
    /** Learns about every failed connection, also one that is repeated without the viewer noticing. */
    @Volatile var failed: ((IOException) -> Unit)? = null

    /** Requests and responses of the last half an hour. */
    val traffic = Traffic()

    /** [closed]: the app has closed this stream itself, so its errors are not failures. */
    fun interceptor(closed: () -> Boolean) = Interceptor { chain ->
        val call = chain.call()
        val q = chain.request()
        val one = traffic.open(Traffic.kind(q.url.encodedPath), "${q.method} ${Traffic.kind(q.url.encodedPath)}, ${q.url.scheme}" + (listOf("Range", "Accept-Encoding").mapNotNull { n -> q.header(n)?.let { "\n$n: $it" } }).joinToString(""))
        val from = System.nanoTime()
        val r = watch(call, closed, one) { chain.proceed(q) }
        one.code = r.code; one.wait = (System.nanoTime() - from) / 1_000_000; one.steps = steps.text()
        one.answer = "${r.protocol} ${r.code} ${r.message}".trim() + (if (r.priorResponse == null) "" else tr(R.string.step_redirected)) + HEADERS.mapNotNull { n -> r.header(n)?.let { "\n$n: ${it.take(200)}" } }.joinToString("")
        if (r.code >= 400 && !call.isCanceled()) HttpError(r.code, 0).let { one.why = Causes.certain(it)?.why.orEmpty(); failed?.invoke(it) }
        val body = r.body
        if (body == null) { traffic.close(one); return@Interceptor r }
        val source = object : ForwardingSource(body.source()) {
            override fun read(sink: Buffer, byteCount: Long): Long {
                val n = watch(call, closed, one) { super.read(sink, byteCount) }
                if (n > 0) { bytes.addAndGet(n); traffic.got(one, n) } else if (n < 0) traffic.close(one)
                return n
            }
            override fun close() { traffic.close(one); super.close() }
        }.buffer()
        r.newBuilder().body(object : ResponseBody() {
            override fun contentType() = body.contentType()
            override fun contentLength() = body.contentLength()
            override fun source() = source
        }).build()
    }

    private inline fun <T> watch(call: Call, closed: () -> Boolean, one: Traffic.Request, block: () -> T): T {
        pending.incrementAndGet()
        try { return block() } catch (e: IOException) {
            // Seeking and closing interrupt a load on purpose; only a timeout is a failure of this kind.
            val meant = closed() || call.isCanceled() || e is InterruptedIOException && e !is SocketTimeoutException || e is Vpn.Blocked ||
                // Only our own side can say this; the other end causes "reset" or "end of stream".
                e is SocketException && e.message.orEmpty().let { it.equals("Socket closed", true) || it.equals("Socket is closed", true) }
            if (meant) one.stopped = true else {
                one.error = Errors.chain(e); one.why = Causes.certain(e)?.why.orEmpty()
                if (one.wait < 0) one.steps = steps.text()
                failed?.invoke(e)
            }
            traffic.close(one)
            throw e
        } finally { pending.decrementAndGet() }
    }

    private companion object {
        /** Those that say something about the stream; others could contain anything. */
        val HEADERS = listOf("Content-Type", "Content-Length", "Content-Range", "Accept-Ranges", "Transfer-Encoding", "Connection", "Retry-After", "Server")
    }
}
