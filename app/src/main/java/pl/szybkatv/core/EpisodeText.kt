package pl.szybkatv.core

import pl.szybkatv.R
import pl.szybkatv.Texts
import pl.szybkatv.tr
import java.text.SimpleDateFormat
import java.util.GregorianCalendar

/** The line under the title of an episode: when it was first shown and how long it is. Whatever is unknown is left out. */
object EpisodeText {
    private val DATE = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})(?!\d).*""")
    private val CLOCK = Regex("""(\d{1,2}):(\d{2}):(\d{2})""")

    /** "2024-01-19" as "19 stycznia 2024"; anything else is not shown. */
    fun date(raw: String): String {
        val (y, m, d) = DATE.matchEntire(raw.trim())?.destructured ?: return ""
        if (y.toInt() < 1900 || m.toInt() !in 1..12 || d.toInt() !in 1..31) return ""
        return SimpleDateFormat("d MMMM yyyy", Texts.locale).format(GregorianCalendar(y.toInt(), m.toInt() - 1, d.toInt()).time)
    }

    private val MARK = Regex("""S(\d+) O(\d+)""")

    /** The database and [mark]s in it always say "S1 O4"; on the screen the letter for the episode depends on the language. */
    fun shown(mark: String): String = MARK.replace(mark) { tr(R.string.episode_mark, it.groupValues[1], it.groupValues[2]) }

    /** From seconds, and without them from "00:48:10". */
    fun minutes(seconds: Int, clock: String): Int {
        val all = if (seconds > 0) seconds else CLOCK.matchEntire(clock.trim())?.destructured?.let { (h, m, s) -> h.toInt() * 3600 + m.toInt() * 60 + s.toInt() } ?: 0
        return if (all <= 0) 0 else maxOf(1, (all + 30) / 60)
    }

    fun line(date: String, minutes: Int) = listOf(date(date), if (minutes > 0) "$minutes min" else "").filter { it.isNotEmpty() }.joinToString("  ·  ")
}
