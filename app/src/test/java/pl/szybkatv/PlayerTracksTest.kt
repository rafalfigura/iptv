package pl.szybkatv

import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.Clock
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.TrackSelector
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import pl.szybkatv.ui.TrackChooser
import java.io.File

/** Real files with EN and PL audio and subtitles: Media3 reading, our rules and the player's selector. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PlayerTracksTest {
    private val context = RuntimeEnvironment.getApplication()

    private class Renderer(private val type: Int) : RendererCapabilities {
        override fun getName() = "r$type"
        override fun getTrackType() = type
        override fun supportsFormat(f: Format) = RendererCapabilities.create(if (androidx.media3.common.MimeTypes.getTrackType(f.sampleMimeType) == type) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE)
        override fun supportsMixedMimeTypeAdaptation() = 0
    }

    /** The tracks of a file as the player sees them. */
    private fun read(file: File): TrackGroupArray {
        val p = ExoPlayer.Builder(context).setUsePlatformDiagnostics(false).build()
        try {
            p.setMediaItem(MediaItem.fromUri(android.net.Uri.fromFile(file))); p.prepare()
            val end = System.nanoTime() + 20_000_000_000L
            while (p.currentTracks.isEmpty && System.nanoTime() < end) { shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(20)); Thread.sleep(5) }
            return TrackGroupArray(*p.currentTracks.groups.map { it.mediaTrackGroup }.toTypedArray())
        } finally { p.release() }
    }

    /** What would play: the audio and subtitle language; "-" means none. */
    private fun plays(file: String, audio: String = "", text: String = "", polishChannel: Boolean = false): String {
        val path = File("src/test/resources/$file").takeIf { it.exists() } ?: File("app/src/test/resources/$file")
        val groups = read(path)
        val all = Tracks((0 until groups.length).map { val g: TrackGroup = groups[it]; Tracks.Group(g, false, IntArray(g.length) { C.FORMAT_HANDLED }, BooleanArray(g.length)) })
        val a = TrackChooser.options(all, C.TRACK_TYPE_AUDIO); val t = TrackChooser.options(all, C.TRACK_TYPE_TEXT)
        val selector = DefaultTrackSelector(context)
        selector.init(object : TrackSelector.InvalidationListener { override fun onTrackSelectionsInvalidated(p: androidx.media3.common.TrackSelectionParameters?) = Unit }, DefaultBandwidthMeter.Builder(context).setClock(Clock.DEFAULT).build())
        selector.parameters = selector.parameters.buildUpon().also { TrackChooser.apply(it, a, t, TrackChooser.choose(a, t, audio, text, polishChannel)) }.build()
        selector.onParametersActivated(selector.parameters) // the player does this before every choice
        val types = listOf(C.TRACK_TYPE_VIDEO, C.TRACK_TYPE_AUDIO, C.TRACK_TYPE_TEXT)
        val r = selector.selectTracks(types.map { Renderer(it) }.toTypedArray(), groups, MediaSource.MediaPeriodId(Any()), Timeline.EMPTY)
        fun lang(n: Int) = r.selections[n]?.selectedFormat?.language ?: "-"
        return "${lang(1)}/${lang(2)}"
    }

    @Test fun polishAudioWithoutSubtitles() { for (x in listOf("mkv", "mp4")) assertEquals(x, "pl/-", plays("pl-en.$x")) }

    @Test fun englishAudioWithPolishSubtitles() { for (x in listOf("mkv", "mp4")) assertEquals(x, "en/pl", plays("en.$x")) }

    @Test fun viewerDecides() {
        assertEquals("en/pl", plays("pl-en.mkv", audio = "angielski"))
        assertEquals("en/-", plays("pl-en.mkv", audio = "angielski", text = "off"))
        assertEquals("pl/en", plays("pl-en.mkv", text = "angielski"))
        assertEquals("en/-", plays("en.mkv", text = "off"))
    }
}
