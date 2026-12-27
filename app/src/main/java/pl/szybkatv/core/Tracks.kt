package pl.szybkatv.core

import java.util.Locale
import pl.szybkatv.R
import pl.szybkatv.Texts
import pl.szybkatv.tr

/** An audio or subtitle track in a file. */
class Track(lang: String?, val label: String = "", val default: Boolean = false, val forced: Boolean = false) {
    /** A two-letter code; playlists also give "pol", "Polish" or just the label "Lektor PL". */
    val code = code(lang.orEmpty()).ifEmpty { code(label) }

    private fun code(s: String): String {
        val t = s.trim().lowercase(Locale.ROOT)
        if (t.isEmpty() || t == "und" || t == "unknown") return ""
        val words = t.split(Regex("[^\\p{L}]+")).filter { it.isNotEmpty() }
        if (words.any { it in PL }) return "pl"
        if (words.any { it in EN }) return "en"
        if (words.size > 1 && t.length > 6) return ""
        val first = words.firstOrNull() ?: return ""
        return THREE[first] ?: first.takeIf { it.length == 2 && it in TWO } ?: ""
    }

    private companion object {
        val PL = setOf("pl", "pol", "polish", "polski", "polskie", "lektor", "dubbing")
        val EN = setOf("en", "eng", "english", "angielski", "angielskie")
        val TWO = Locale.getISOLanguages().toSet()
        val THREE = HashMap<String, String>().apply {
            for (l in Locale.getISOLanguages()) try { put(Locale(l).isO3Language, l) } catch (_: Exception) {}
            putAll(mapOf("ger" to "de", "fre" to "fr", "cze" to "cs", "slo" to "sk", "dut" to "nl", "rum" to "ro", "gre" to "el", "chi" to "zh", "per" to "fa", "alb" to "sq", "arm" to "hy", "baq" to "eu", "bur" to "my", "geo" to "ka", "ice" to "is", "mac" to "mk", "may" to "ms", "tib" to "bo", "wel" to "cy"))
        }
    }
}

/** Audio is always Polish, then English, then the file's default; subtitles with any audio other than Polish. */
object Tracks {
    fun audio(all: List<Track>): Int = first(all, "pl") ?: first(all, "en") ?: all.indexOfFirst { it.default }.takeIf { it >= 0 } ?: if (all.isEmpty()) -1 else 0

    /**
     * -1 means subtitles off. [audio] is the language code of the playing audio: with Polish, subtitles are unnecessary; with any other,
     * English and unknown included, Polish ones are used, and when there are none, English ones.
     */
    fun text(audio: String, all: List<Track>): Int {
        if (audio == "pl") return -1
        // Forced ones translate only inserts, so they do not replace full ones in the other language.
        val full = all.filter { !it.forced }
        for (list in listOf(full, all)) (first(list, "pl") ?: first(list, "en"))?.let { return all.indexOf(list[it]) }
        return -1
    }

    /** Full subtitles before forced ones (those translate only inserts). */
    private fun first(all: List<Track>, code: String): Int? =
        all.indices.filter { all[it].code == code }.minByOrNull { if (all[it].forced) 1 else 0 }

    fun name(t: Track): String = if (t.code.isEmpty()) t.label.ifEmpty { tr(R.string.unknown_language) } else Locale(t.code).getDisplayLanguage(Texts.locale).ifEmpty { t.code }

    /** Order on the selection list: Polish, English, the rest alphabetically, unknown at the end. */
    fun order(all: List<Track>): List<Int> = all.indices.sortedWith(
        compareBy<Int> { when (all[it].code) { "pl" -> 0; "en" -> 1; "" -> 3; else -> 2 } }
            .thenComparator { a, b -> java.text.Collator.getInstance(Texts.locale).compare(name(all[a]), name(all[b])) }
    )
}
