package pl.szybkatv.ui

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks as PlayerTracks
import androidx.media3.common.util.UnstableApi
import pl.szybkatv.core.Track
import pl.szybkatv.core.Tracks

/** Translates the rules from [Tracks] into player settings. */
@OptIn(UnstableApi::class)
object TrackChooser {
    class Option(val group: PlayerTracks.Group, val index: Int, val track: Track, val on: Boolean)

    fun options(tracks: PlayerTracks?, type: Int): List<Option> = tracks?.groups.orEmpty().filter { it.type == type }.flatMap { g ->
        (0 until g.length).filter { g.isTrackSupported(it) }.map {
            val f = g.getTrackFormat(it)
            Option(g, it, Track(f.language, f.label.orEmpty(), f.selectionFlags and C.SELECTION_FLAG_DEFAULT != 0, f.selectionFlags and C.SELECTION_FLAG_FORCED != 0), g.isTrackSelected(it))
        }
    }

    /** Name on the list; a repeated language gets a number. */
    fun name(all: List<Option>, i: Int): String {
        val t = all[i].track
        val same = all.indices.filter { Tracks.name(all[it].track) == Tracks.name(t) }
        val extra = if (t.label.isNotEmpty() && t.code.isNotEmpty() && same.size > 1) " (${t.label})" else ""
        return Tracks.name(t) + extra + if (same.size > 1) " ${same.indexOf(i) + 1}" else ""
    }

    /** Numbers of the selected tracks; -1 means none. */
    class Choice(val audio: Int, val text: Int)

    /** [manualAudio] and [manualText] are the viewer's choice for this title: a name from the list, "off" or empty. */
    fun choose(audio: List<Option>, text: List<Option>, manualAudio: String, manualText: String, polishChannel: Boolean): Choice {
        fun manual(m: String, all: List<Option>): Int? = when (m) { "" -> null; "off" -> -1; else -> all.indices.firstOrNull { name(all, it) == m } }
        val a = manual(manualAudio, audio) ?: Tracks.audio(audio.map { it.track })
        // Polish channels often do not give a language; without this, subtitles would turn on there.
        val code = audio.getOrNull(a)?.track?.code.orEmpty().ifEmpty { if (polishChannel) "pl" else "" }
        return Choice(a, manual(manualText, text) ?: Tracks.text(code, text.map { it.track }))
    }

    fun apply(b: TrackSelectionParameters.Builder, audio: List<Option>, text: List<Option>, c: Choice) {
        b.clearOverridesOfType(C.TRACK_TYPE_AUDIO); b.clearOverridesOfType(C.TRACK_TYPE_TEXT)
        if (audio.map { it.track.code + it.track.label }.distinct().size > 1) audio.getOrNull(c.audio)?.let { o ->
            // Different bitrates of the same language are left for the player to choose.
            val same = audio.filter { it.group === o.group && it.track.code == o.track.code && it.track.label == o.track.label }.map { it.index }
            b.setOverrideForType(TrackSelectionOverride(o.group.mediaTrackGroup, same))
        }
        b.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, c.text < 0)
        text.getOrNull(c.text)?.let { b.setOverrideForType(TrackSelectionOverride(it.group.mediaTrackGroup, it.index)) }
    }
}
