package pl.szybkatv

import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import pl.szybkatv.core.Track
import pl.szybkatv.core.Tracks

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Words::class)
class TracksTest {
    private fun all(vararg l: String) = l.map { Track(it) }

    @Test fun codes() {
        for (s in listOf("pl", "pol", "Polish", "pl-PL", "POL")) assertEquals(s, "pl", Track(s).code)
        assertEquals("pl", Track("und", "Lektor PL").code); assertEquals("pl", Track(null, "Polski (dubbing)").code)
        assertEquals("en", Track("eng").code); assertEquals("de", Track("ger").code); assertEquals("de", Track("deu").code)
        assertEquals("", Track(null).code); assertEquals("", Track("und", "Komentarz reżysera").code)
    }

    @Test fun audioPolishThenEnglishThenDefault() {
        assertEquals(2, Tracks.audio(all("de", "en", "pol"))); assertEquals(1, Tracks.audio(all("de", "en")))
        assertEquals(1, Tracks.audio(listOf(Track("de"), Track("fr", default = true)))); assertEquals(0, Tracks.audio(all("de", "fr")))
        assertEquals(-1, Tracks.audio(emptyList()))
    }

    /** Polish audio: no subtitles. Any other: Polish, then English. All spellings of codes and tracks without a language. */
    @Test fun subtitlesForEveryCombination() {
        val pl = listOf("pl", "pol", "pl-PL"); val en = listOf("en", "eng", "en-US"); val none = listOf(null, "und", "")
        fun picked(audio: String?, text: List<String?>) = Tracks.text(Track(audio).code, text.map { Track(it) }).let { if (it < 0) null else text[it] }
        for (p in pl) for (e in en) for (n in none) {
            for (t in listOf(listOf(p), listOf(e), listOf(e, p), listOf(n), emptyList())) assertEquals("$p / $t", null, picked(p, t))
            for (a in en + none + "de") {
                assertEquals(p, picked(a, listOf(p))); assertEquals(p, picked(a, listOf(e, p))); assertEquals(p, picked(a, listOf("de", n, e, p)))
                assertEquals(e, picked(a, listOf(e))); assertEquals(e, picked(a, listOf("de", n, e)))
                assertEquals(null, picked(a, listOf(n))); assertEquals(null, picked(a, listOf("de", n))); assertEquals(null, picked(a, emptyList()))
            }
        }
    }

    @Test fun forcedSubtitlesAreTheLastResort() {
        val f = Track("pl", forced = true)
        assertEquals(1, Tracks.text("en", listOf(f, Track("pl")))); assertEquals(1, Tracks.text("en", listOf(f, Track("en"))))
        assertEquals(0, Tracks.text("en", listOf(f, Track("de"))))
    }

    @Test fun listOrder() {
        val t = all("fr", "und", "eng", "de", "pl")
        assertEquals(listOf("polski", "angielski", "francuski", "niemiecki", "nieznany język"), Tracks.order(t).map { Tracks.name(t[it]) })
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Words::class)
class SeekTextTest {
    @Test fun minutes() = assertEquals(listOf("Została 1 min", "Zostały 2 min", "Zostało 5 min", "Zostało 12 min", "Zostały 22 min"),
        listOf(1, 2, 5, 12, 22).map { pl.szybkatv.core.Seek.left(it * 60_000L) })

    @Test fun days() {
        val utc = java.util.TimeZone.getTimeZone("UTC"); val h = 3600_000L; val now = 100 * 24 * h + h
        assertEquals(listOf("dzisiaj", "wczoraj", "3 dni temu"), listOf(0L, 2 * h, 72 * h).map { pl.szybkatv.core.Seek.daysAgo(now - it, now, utc) })
    }
}
