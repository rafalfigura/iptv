package pl.szybkatv.core

import java.util.Calendar
import java.util.TimeZone

/** One broadcast on one channel. [station] is the same for all quality versions of a channel, [item] is the channel to play. */
class Showing(val start: Long, val stop: Long, val item: Long, val channel: String, val station: String, val logo: String = "", /** Number of the description. */ val body: Long = 0) {
    fun on(now: Long) = now in start until stop
}

/** Everything the TV guide knows about one title: what it is and when it is on, from the nearest broadcast. */
class Airing(val title: String, /** [Airings.UNKNOWN], [Kind.MOVIE], [Kind.SERIES] or [Airings.OTHER]. */ val kind: Int, val year: Int, val icon: String, val showings: List<Showing>, private val group: String,
    /** Never the number of an item: those are positive, and small negative ones mean headers. */ val id: Long = -16 - (Merge.hash(kind, group) ushr 2)) {
    /** The one on now or the next one; null when all of them have ended. */
    fun next(now: Long) = showings.firstOrNull { it.stop > now }
    /** The same result, now known to be a film or a series; the number stays, so that the selection does not move. */
    fun with(kind: Int) = Airing(title, kind, year, icon, showings, group, id)
}

/** Search results from the TV guide: what kind of programme it is, which broadcasts belong together and how to say when. */
object Airings {
    const val UNKNOWN = 0
    /** Certainly neither a film nor a series. */
    const val OTHER = 3

    /** One broadcast before grouping. */
    class Raw(val title: String, val kind: Int, val year: Int, val icon: String, val showing: Showing)

    private val SERIAL = setOf("telenowela", "sitcom", "miniserial", "miniserie", "soap", "series", "serie", "serien")
    private val FILM = setOf("film", "filmy", "movie", "movies", "spielfilm", "fernsehfilm")
    private val GENRE = setOf("komedia", "dramat", "thriller", "horror", "western", "melodramat", "sensacja", "comedy", "drama")
    private val REST = setOf("program", "programma", "magazyn", "magazin", "wiadomosci", "informacje", "news", "nachrichten", "sport", "sports", "koncert", "reportaz", "cykl",
        "reality", "talk", "show", "teleturniej", "kurs", "muzyka", "music", "publicystyka", "football", "basketball", "kabaret", "pogoda", "religia")

    /** What it is by the guide's own words; without certainty [UNKNOWN]. */
    fun kind(categories: List<String>, episode: String, minutes: Long): Int {
        val words = categories.map { Names.norm(it).split(' ') }
        val part = episode.isNotEmpty()
        val sport = words.any { w -> w.any { it.startsWith("sport") } }
        if (!sport && words.any { w -> w.any { it.startsWith("serial") || it in SERIAL || it.endsWith("serie") } }) return Kind.SERIES
        // A long film shown in two or three parts is still a film.
        if (words.any { it[0] in FILM }) return if (part && !(minutes >= 70 && PARTS.containsMatchIn(episode))) Kind.SERIES else Kind.MOVIE
        if (words.any { w -> w[0] in REST || w[0].startsWith("sport") }) return OTHER
        if (part) return Kind.SERIES
        return if (minutes >= 70 && words.any { it[0] in GENRE }) Kind.MOVIE else UNKNOWN
    }

    private val PARTS = Regex("""(?i)^e?\s*[1-3]\s*(?:/\s*[23]|-\s*ost)""")
    private val ENDS = charArrayOf(' ', ',', '-', '–', ':', ';', '\\')
    private val QUOTED = Regex("""^["„”“«]([^"„”“«»]+)["”“»]$""")
    private const val SEASON_MARK = """(?:(?:sezon|seria|season|s)\.?\s*\d{1,3}|(?:(?:sezon|seria)\s+|s\.\s*)[IVX]{1,5})"""
    private val EPISODE = Regex("""(?i)[\s,:;(\[\-–]+(?:$SEASON_MARK[\s,:\-–]*)?(?:(?:odcinek|episode|odc\.?|ep\.?)\s*\d|e\d).*$""")
    private val SEASON = Regex("""(?i)[\s,:;(\[\-–]+$SEASON_MARK\s*[)\]]?$""")
    private val IN_BRACKETS = Regex("""\s*\(\d{1,5}(?:/\d+)?\)$""")
    private val NUMBER = Regex("""\s+\d{1,2}$""")
    private val TAIL = Regex("""^(.*\D)\s(\d{1,2})$""")

    /** The title without quotes and, unless it is a film, without an episode number. */
    fun base(title: String, kind: Int): String {
        var s = title.trim(*ENDS).let { if (it.count { c -> c == '"' } % 2 == 1) it.replace("\"", "") else it }.let { QUOTED.find(it)?.groupValues?.get(1)?.trim() ?: it }
        if (kind != Kind.MOVIE) for (r in listOf(EPISODE, IN_BRACKETS, SEASON)) s = r.replace(s, "").trim(*ENDS).ifEmpty { s }
        return s.ifEmpty { title }
    }

    /** A film or a series known from outside the guide. */
    class Work(val names: List<String>, val year: Int, val kind: Int)

    /**
     * What an unknown broadcast is according to [works]: with a year it must agree, and without one the title may belong only to a single film,
     * and the broadcast must be long enough for a film. Otherwise it stays unknown, because "Fakty" may well be a title of some film too.
     */
    fun recognise(a: Airing, works: List<Work>): Airing {
        if (a.kind != UNKNOWN) return a
        val fold = Search.foldTitle(Names.norm(base(a.title, UNKNOWN)))
        val same = works.filter { w -> w.names.any { Search.foldTitle(Names.norm(it)) == fold } }
        val kinds = (if (a.year > 0) same.filter { it.year > 0 && Math.abs(it.year - a.year) <= 1 } else same).map { it.kind }.distinct()
        val kind = kinds.singleOrNull() ?: return a
        if (a.year > 0) return a.with(kind)
        return if (kind == Kind.MOVIE && same.map { it.year }.distinct().size == 1 && a.showings.all { it.stop - it.start >= 75 * Timeline.MINUTE }) a.with(kind) else a
    }

    /** Broadcasts of the same title together, from the group with the nearest one. */
    fun group(all: List<Raw>): List<Airing> {
        class One(val raw: Raw, var title: String, var fold: String)
        val ones = all.map { r -> base(r.title, r.kind).let { One(r, it, Search.foldTitle(Names.norm(it)).ifEmpty { it }) } }
        // "Chicago P.D. 11" and "Chicago P.D. 12" are seasons; the lone "Stacja 19" is a name.
        val folds = ones.filter { it.raw.kind == Kind.SERIES }.mapTo(HashSet()) { it.fold }
        val seasons = folds.mapNotNull { TAIL.find(it)?.groupValues?.get(1) }.groupingBy { it }.eachCount().filter { it.value > 1 || it.key in folds }.keys
        for (o in ones) {
            val short = TAIL.find(o.fold)?.groupValues?.get(1) ?: continue
            // Without a kind a number is a season only when the title without it is a known series.
            if (o.raw.kind == Kind.SERIES && short in seasons || o.raw.kind == UNKNOWN && short in folds) { o.fold = short; o.title = NUMBER.replace(o.title, "") }
        }
        val out = ArrayList<Airing>()
        for ((fold, same) in ones.groupBy { it.fold }) {
            val sure = same.map { it.raw.kind }.filter { it != UNKNOWN }.distinct()
            // A broadcast of an unknown kind joins the only known one.
            for ((kind, l) in same.groupBy { if (it.raw.kind == UNKNOWN && sure.size == 1) sure[0] else it.raw.kind }) {
                val years = if (kind != Kind.MOVIE) emptyList() else l.map { it.raw.year }.filter { it > 0 }.distinct().sorted()
                // Films of the same title from different years are different films; sources often differ by one year.
                val films = years.fold(ArrayList<ArrayList<Int>>()) { a, y -> if (a.isEmpty() || y - a.last().last() > 1) a += arrayListOf(y) else a.last() += y; a }
                for ((n, part) in l.groupBy { o -> films.indexOfFirst { o.raw.year in it }.let { if (it < 0 && films.size == 1) 0 else it } }) {
                    val year = films.getOrNull(n)?.first() ?: if (kind == UNKNOWN) l.map { it.raw.year }.distinct().singleOrNull() ?: 0 else 0
                    val shown = part.minBy { it.raw.showing.start }
                    out += Airing(shown.title, kind, year, part.firstOrNull { it.raw.icon.isNotEmpty() }?.raw?.icon.orEmpty(), once(part.map { it.raw.showing }), "$fold:$year")
                }
            }
        }
        return out.sortedBy { it.showings[0].start }
    }

    /** Two guides give the same broadcast a few minutes apart; on one station it is still one. */
    private fun once(l: List<Showing>): List<Showing> {
        val last = HashMap<String, Long>()
        return l.sortedBy { it.start }.filter { s -> val before = last[s.station]; (before == null || s.start - before >= 5 * Timeline.MINUTE).also { if (it) last[s.station] = s.start } }
    }

    private val DAYS = arrayOf("niedziela", "poniedziałek", "wtorek", "środa", "czwartek", "piątek", "sobota")

    /** "dziś", "jutro", a day of the week or, further away, a date. */
    fun day(at: Long, now: Long, zone: TimeZone = TimeZone.getDefault()): String {
        fun from(n: Int) = Timeline.day(now, n, 0, zone)
        val c = Calendar.getInstance(zone).apply { timeInMillis = at }
        return when {
            at < from(0) -> "wczoraj"; at < from(1) -> "dziś"; at < from(2) -> "jutro"
            at < from(7) -> DAYS[c.get(Calendar.DAY_OF_WEEK) - 1]
            else -> "%d.%02d".format(java.util.Locale.ROOT, c.get(Calendar.DAY_OF_MONTH), c.get(Calendar.MONTH) + 1)
        }
    }

    fun hour(at: Long, zone: TimeZone = TimeZone.getDefault()): String =
        Calendar.getInstance(zone).run { timeInMillis = at; "%02d:%02d".format(java.util.Locale.ROOT, get(Calendar.HOUR_OF_DAY), get(Calendar.MINUTE)) }

    /** "teraz do 21:45" or "jutro 20:00". */
    fun time(s: Showing, now: Long, zone: TimeZone = TimeZone.getDefault()) =
        if (s.on(now)) "teraz do ${hour(s.stop, zone)}" else "${day(s.start, now, zone)} ${hour(s.start, zone)}"
}
