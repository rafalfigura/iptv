package pl.szybkatv.core

/** The line under the title of an episode: when it was first shown and how long it is. Whatever is unknown is left out. */
object EpisodeText {
    private val MONTHS = listOf("stycznia", "lutego", "marca", "kwietnia", "maja", "czerwca", "lipca", "sierpnia", "września", "października", "listopada", "grudnia")
    private val DATE = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})(?!\d).*""")
    private val CLOCK = Regex("""(\d{1,2}):(\d{2}):(\d{2})""")

    /** "2024-01-19" as "19 stycznia 2024"; anything else is not shown. */
    fun date(raw: String): String {
        val (y, m, d) = DATE.matchEntire(raw.trim())?.destructured ?: return ""
        val month = MONTHS.getOrNull(m.toInt() - 1) ?: return ""
        return if (y.toInt() < 1900 || d.toInt() !in 1..31) "" else "${d.toInt()} $month $y"
    }

    /** From seconds, and without them from "00:48:10". */
    fun minutes(seconds: Int, clock: String): Int {
        val all = if (seconds > 0) seconds else CLOCK.matchEntire(clock.trim())?.destructured?.let { (h, m, s) -> h.toInt() * 3600 + m.toInt() * 60 + s.toInt() } ?: 0
        return if (all <= 0) 0 else maxOf(1, (all + 30) / 60)
    }

    fun line(date: String, minutes: Int) = listOf(date(date), if (minutes > 0) "$minutes min" else "").filter { it.isNotEmpty() }.joinToString("  ·  ")
}
