package pl.szybkatv.ui

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import pl.szybkatv.core.Ahead
import pl.szybkatv.core.Origin
import pl.szybkatv.data.Account
import pl.szybkatv.data.Line
import pl.szybkatv.data.Net
import pl.szybkatv.data.Source
import pl.szybkatv.data.Vpn
import java.io.File
import java.io.IOException
import kotlin.concurrent.thread

/** Connects the player with [Line]: every opening gets its own connections, and the previous ones are closed by then. */
@OptIn(UnstableApi::class)
class Feed(
    private val line: Line,
    /** Where a film is kept ahead of the viewer; null = nowhere. */
    private val dir: File? = null,
    /** The download of a film broke, but the reserve hides it from the viewer. Called on another thread. */
    private val trouble: (IOException) -> Unit = {},
    private val guard: () -> Unit,
) {
    private var stream: Line.Stream? = null
    private var stored: Stored? = null

    /** A film downloaded ahead, together with what the player asks its source about. */
    private class Stored(val url: String, val ahead: Ahead) {
        @Volatile var uri: Uri? = null
        @Volatile var headers = emptyMap<String, List<String>>()
    }

    /** How many ms of the film are ready on the disk; -1 when not known or not used. */
    val reserve get() = stored?.ahead?.reserve ?: -1

    /** [play] is the viewer's intent: opening a stream alone never lifts a pause. */
    fun open(p: ExoPlayer, url: String, start: Long, ua: String, referer: String, account: Source?, limit: Int, play: Boolean, /** A film or an episode: worth downloading ahead. */ film: Boolean = false) {
        close(p)
        val s = line.open(account?.login?.base?.toHttpUrlOrNull()?.host, limit).also { stream = it }
        val http = OkHttpDataSource.Factory(s).setUserAgent(Net.header(ua).ifEmpty { Net.DEFAULT_UA })
            .setDefaultRequestProperties(if (referer.isEmpty()) emptyMap() else mapOf("Referer" to Net.header(referer)))
        // Every opening of a stream, an HLS segment included, goes through the VPN guard.
        val direct = ResolvingDataSource.Factory(http) { spec: DataSpec -> guard(); spec }
        val source = DefaultMediaSourceFactory(
            (if (film) ahead(url) else null)?.let { from(it, direct, s) } ?: direct,
            DefaultExtractorsFactory().setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            )
        ).createMediaSource(MediaItem.fromUri(url))
        p.setMediaSource(source, start)
        p.prepare()
        p.playWhenReady = play
    }

    /** The same film goes on from what is already on the disk. HLS comes in small files with their own rules, so it is left alone. */
    private fun ahead(url: String): Stored? {
        stored?.let { if (it.url == url && !it.ahead.broken) return it }
        val broken = stored?.let { it.url == url && it.ahead.broken } == true
        forget()
        val to = dir ?: return null
        if (broken || Util.inferContentType(Uri.parse(url)) != C.CONTENT_TYPE_OTHER || !Uri.parse(url).scheme.orEmpty().startsWith("http")) return null
        to.mkdirs()
        if (!Ahead.fits(to.usableSpace)) return null
        // After a refusal the server is asked again only when the viewer has nothing more to watch.
        val refused = { e: IOException -> generateSequence<Throwable>(e) { it.cause }.any { it is HttpDataSource.InvalidResponseCodeException && (it.responseCode in 400..499 || Account.refusal(it.responseCode)) } }
        return Stored(url, Ahead(to, { to.usableSpace }, refused, { e -> if (generateSequence<Throwable>(e) { it.cause }.none { it is Vpn.Blocked }) trouble(e) })).also { stored = it }
    }

    private fun from(to: Stored, direct: DataSource.Factory, s: Line.Stream): DataSource.Factory {
        val reader = to.ahead.start(object : Origin {
            private var source: DataSource? = null
            override fun open(at: Long): Long {
                val d = direct.createDataSource().also { source = it }
                val left = d.open(DataSpec.Builder().setUri(to.url).setPosition(at).build())
                to.uri = d.uri; to.headers = d.responseHeaders
                return if (left == C.LENGTH_UNSET.toLong()) -1 else left
            }
            override fun read(b: ByteArray) = source!!.read(b, 0, b.size)
            override fun close() { try { source?.close() } catch (_: IOException) {}; source = null }
            override fun cut() = s.cut()
        })
        return DataSource.Factory { Local(to, reader) }
    }

    /** What the player sees: a film that is simply there, at the pace of the disk. */
    private class Local(private val to: Stored, private val reader: (Long) -> Ahead.Reader) : BaseDataSource(true) {
        private var r: Ahead.Reader? = null
        private var left = -1L
        private var told = false

        override fun open(spec: DataSpec): Long {
            transferInitializing(spec)
            val length = reader(spec.position).also { r = it }.open()
            if (length in 0 until spec.position) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            left = if (spec.length != C.LENGTH_UNSET.toLong()) spec.length else if (length >= 0) length - spec.position else -1
            told = true
            transferStarted(spec)
            return left
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (left == 0L) return C.RESULT_END_OF_INPUT
            val n = r!!.read(b, off, if (left > 0) minOf(left, len.toLong()).toInt() else len)
            if (n < 0) return C.RESULT_END_OF_INPUT
            if (left > 0) left -= n
            bytesTransferred(n)
            return n
        }
        override fun getUri() = if (r == null) null else to.uri
        override fun getResponseHeaders() = to.headers
        override fun close() { r?.close(); r = null; if (told) { told = false; transferEnded() } }
    }

    /** Called often, on the thread of the player: its length tells how many bytes 15 minutes are. */
    fun look(p: ExoPlayer) { stored?.ahead?.duration = p.duration }

    /**
     * The network is gone: true when the film goes on from the disk. No new connection gets past the guard, so nothing leaks;
     * the player reports an error only when the reserve runs out.
     */
    fun offline(p: ExoPlayer): Boolean {
        if (stream == null || p.playbackState != Player.STATE_READY || stored?.ahead?.holds != true) return false
        stream?.cut()
        return true
    }

    fun online() { stored?.ahead?.wake() }

    /** What came was not a film, e.g. a page with a message: it must not be read again from the disk. */
    fun failed(e: PlaybackException) { if (e.errorCode !in 2000..2999) forget() }

    /** Nobody watches this film any more. */
    fun forget() {
        val old = stored?.ahead ?: return
        stored = null
        old.stop()
        thread { old.delete() }
    }

    /** The player stops in the background, so connections are broken here, at once. */
    fun close(p: ExoPlayer?) {
        p?.stop()
        stored?.ahead?.stop()
        stream?.close()
        stream = null
    }

    companion object { /** In the cache directory. */ const val DIR = "ahead" }
}
