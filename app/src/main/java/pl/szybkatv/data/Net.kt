package pl.szybkatv.data

import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import pl.szybkatv.R
import pl.szybkatv.tr

/** The server answered but refused; [retryAfter] in seconds when it told us to wait. */
class HttpError(val code: Int, val retryAfter: Long) : IOException(tr(R.string.server_code, code))

/** A download interrupted because playback started. */
class Halted : IOException(tr(R.string.halted))

object Net {
    /** One request in progress; [big] is a playlist or TV guide download. */
    private class Active(val host: String?, val big: Boolean) {
        @Volatile var call: Call? = null
        @Volatile var stopped = false
        fun stop() { stopped = true; call?.cancel() }
    }
    private val active = java.util.concurrent.CopyOnWriteArraySet<Active>()

    /** No big downloads during playback: the account may allow only one connection. */
    @Volatile var halted = false
        set(on) { field = on; if (on) active.forEach { if (it.big) it.stop() } }

    /** The account server a stream is coming from right now: nothing else may connect to it then. */
    @Volatile var reserved: String? = null
        set(host) { field = host; if (host != null) active.forEach { if (it.host == host) it.stop() } }

    private val turns = java.util.concurrent.ConcurrentHashMap<String, java.util.concurrent.locks.ReentrantLock>()

    /**
     * Questions to one account server go one after another, because an account may allow a single connection.
     * After [wait] ms the turn comes anyway, so that someone waiting for episodes does not wait for a whole playlist.
     */
    fun <T> turn(url: String, wait: Long, block: () -> T): T {
        val lock = turns.getOrPut(url.toHttpUrlOrNull()?.host ?: return block()) { java.util.concurrent.locks.ReentrantLock(true) }
        val mine = lock.tryLock(wait, TimeUnit.MILLISECONDS)
        try { return block() } finally { if (mine) lock.unlock() }
    }

    /** The connection broke while the answer was being read. The text has no address in it, unlike the one from the system. */
    class Cut(e: IOException) : IOException(tr(R.string.connection_cut), e)

    const val DEFAULT_UA = "SzybkaTV/1.0 (Android TV)"

    /** Set once at start; without the tunnel it throws before any connection is made. */
    @Volatile var guard: () -> Unit = { throw IOException(tr(R.string.guard_off)) }

    /** The tunnel's client; set once at start. */
    @Volatile var client: () -> OkHttpClient = { Tunnel.none.client }

    /** A header from a playlist may contain characters that HTTP does not allow. */
    fun header(text: String) = text.filter { it in ' '..'~' }.trim()

    fun open(url: String, ua: String = "", timeout: Int = 20_000, bearer: String = "", big: Boolean = false, /** The longest total time in ms; 0 without a limit. */ whole: Int = 0, /** Receives a way to cancel. */ cancel: (() -> Unit) -> Unit = {}, /** Where connecting is allowed, also after a redirect. */ allow: (String) -> Boolean = { true }): InputStream {
        val a = Active(url.toHttpUrlOrNull()?.host, big)
        active += a
        cancel { a.stop() }
        var done = false
        try {
            var target = url
            repeat(6) {
                if (!allow(target)) throw IOException(tr(R.string.server_not_allowed))
                val r = try { send(target, ua, timeout, bearer, a, whole) } catch (e: Vpn.Blocked) { throw e } catch (e: IOException) { throw if (a.stopped) Halted() else unreachable(e) }
                // A redirect must not be followed with a token, because it would reach a foreign server.
                if (r.code in 300..399 && bearer.isEmpty()) {
                    val next = r.header("Location")?.let { r.request.url.resolve(it) }
                    r.close()
                    target = (next ?: throw IOException(tr(R.string.empty_redirect))).toString()
                    return@repeat
                }
                if (r.code != 200) {
                    val wait = r.header("Retry-After")?.trim()?.toLongOrNull() ?: 0
                    r.close()
                    throw HttpError(r.code, wait)
                }
                done = true
                return Body(r.body!!.byteStream(), a)
            }
            throw IOException(tr(R.string.many_redirects))
        } finally { if (!done) active -= a }
    }

    private class Body(s: InputStream, private val a: Active) : java.io.FilterInputStream(s) {
        private inline fun <T> io(block: () -> T): T = try { block() } catch (e: IOException) { throw if (a.stopped) Halted() else Cut(e) }
        override fun read() = io { super.read() }
        override fun read(b: ByteArray, off: Int, len: Int) = io { super.read(b, off, len) }
        override fun close() { active -= a; super.close() }
    }

    private fun send(url: String, ua: String, timeout: Int, bearer: String, a: Active, whole: Int): Response {
        guard()
        val b = try { Request.Builder().url(url) } catch (e: IllegalArgumentException) { throw IOException(tr(R.string.bad_address)) }
        b.header("User-Agent", header(ua).ifEmpty { DEFAULT_UA })
        if (bearer.isNotEmpty()) b.header("Authorization", "Bearer $bearer")
        val call = client().newBuilder().followRedirects(false)
            .connectTimeout(timeout.toLong(), TimeUnit.MILLISECONDS).readTimeout(if (whole > 0) timeout.toLong() else timeout * 3L, TimeUnit.MILLISECONDS).callTimeout(whole.toLong(), TimeUnit.MILLISECONDS).build()
            .newCall(b.build())
        a.call = call
        if (a.stopped || a.big && halted || a.host != null && a.host == reserved) { a.stopped = true; throw Halted() }
        return call.execute()
    }

    /** No answer at all. */
    class Silent(e: IOException) : IOException(tr(R.string.server_silent), e)

    private fun unreachable(e: IOException) = Silent(e)

    fun text(url: String, ua: String = ""): String =
        open(url, ua, 10_000).use { it.readBytes().toString(Charsets.UTF_8) }

    fun download(url: String, ua: String, to: File, progress: (Long) -> Unit) {
        if (halted) throw Halted()
        save(open(url, ua, big = true), to, progress)
    }

    private fun save(source: InputStream, to: File, progress: (Long) -> Unit) {
        source.use { input ->
            to.outputStream().use { out ->
                val buf = ByteArray(1 shl 16)
                var total = 0L
                var shown = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    guard()
                    if (halted) throw Halted()
                    out.write(buf, 0, n)
                    total += n
                    if (total - shown > 1 shl 20) { shown = total; progress(total) }
                }
            }
        }
    }
}
