package pl.szybkatv.ui

import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import pl.szybkatv.data.Line
import pl.szybkatv.data.Net
import pl.szybkatv.data.Source

/** Connects the player with [Line]: every opening gets its own connections, and the previous ones are closed by then. */
@OptIn(UnstableApi::class)
class Feed(private val line: Line, private val guard: () -> Unit) {
    private var stream: Line.Stream? = null

    /** [play] is the viewer's intent: opening a stream alone never lifts a pause. */
    fun open(p: ExoPlayer, url: String, start: Long, ua: String, referer: String, account: Source?, limit: Int, play: Boolean) {
        close(p)
        val s = line.open(account?.login?.base?.toHttpUrlOrNull()?.host, limit).also { stream = it }
        val http = OkHttpDataSource.Factory(s).setUserAgent(Net.header(ua).ifEmpty { Net.DEFAULT_UA })
            .setDefaultRequestProperties(if (referer.isEmpty()) emptyMap() else mapOf("Referer" to Net.header(referer)))
        val source = DefaultMediaSourceFactory(
            // Every opening of a stream, an HLS segment included, goes through the VPN guard.
            ResolvingDataSource.Factory(http) { spec: DataSpec -> guard(); spec },
            DefaultExtractorsFactory().setTsExtractorFlags(
                DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS
            )
        ).createMediaSource(MediaItem.fromUri(url))
        p.setMediaSource(source, start)
        p.prepare()
        p.playWhenReady = play
    }

    /** The player stops in the background, so connections are broken here, at once. */
    fun close(p: ExoPlayer?) {
        p?.stop()
        stream?.close()
        stream = null
    }
}
