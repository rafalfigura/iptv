package pl.szybkatv.core

/** Which items from the playlists are the same thing in several versions. When in doubt they stay separate. */
object Merge {
    class Entry(val id: Long, val kind: Int, val name: String, val region: String, val quality: Int, val year: Int, val cat: Long = -1, /** Full name without quality marks, from [Names.bare]. */ val bare: String = "", /** TMDB number; 0 when unknown. */ val number: Int = 0)

    private val NOTE = Regex("""\[[^\]]*]|\((?:not 24/7|geo-blocked|backup)\)""", RegexOption.IGNORE_CASE)
    private val SPACES = Regex("""\s+""")

    /** Name used for comparison; the plus stays, because "Polsat +1" and "Canal+" are different stations from "Polsat 1" and "Canal". */
    fun title(kind: Int, name: String, norm: String = Names.norm(name)): String =
        if (kind == Kind.LIVE) SPACES.replace(Names.norm(NOTE.replace(name, " ").replace("+", " plus ")), " ").trim()
        else Search.foldTitle(norm)

    /** A hash for a first search for duplicates; the full keys from [keys] decide about merging anyway. */
    fun hash(kind: Int, title: String): Long { var h = 1125899906842597L + kind; for (c in title) h = 31 * h + c.code; return h }

    /** The title as a provider that loses the letter "ó" writes it ("Królik" as "KRLIK"); null when there is nothing to lose. */
    fun lost(kind: Int, name: String): String? = if (kind == Kind.LIVE || 'ó' !in name && 'Ó' !in name) null else title(kind, name.replace("ó", "").replace("Ó", ""))

    /** Words that are left of others ("góra", "skóra") without the letter: a title with one may really be a different one. */
    private val WORDS = setOf("gra", "gry", "gre", "gro", "skra", "skry", "piro")
    private fun risky(whole: String, short: String): Boolean = whole.split(' ').toSet().let { a -> short.split(' ').any { it in WORDS && it !in a } }

    /** Titles without their "ó" become the whole ones, but only with the same year and when just one title fits. */
    private fun mended(all: List<Entry>): List<Entry> {
        val whole = HashMap<String, ArrayList<Entry>>()
        for (e in all) if (e.year > 0) lost(e.kind, e.name)?.let { whole.getOrPut("${e.kind}:$it:${e.year}") { ArrayList() } += e }
        if (whole.isEmpty()) return all
        return all.map { e ->
            if (e.kind == Kind.LIVE || e.year <= 0) return@map e
            val mine = title(e.kind, e.name)
            val fit = whole["${e.kind}:$mine:${e.year}"] ?: return@map e
            val one = fit.map { title(it.kind, it.name) }.distinct().singleOrNull() ?: return@map e
            if (one == mine || risky(one, mine)) return@map e
            val numbers = fit.map { it.number }.filter { it > 0 }.distinct()
            // Several films of this title and year: without a number it is not known which one this is.
            if (e.number == 0 && numbers.size > 1) return@map e
            val twin = fit.firstOrNull { it.number > 0 } ?: fit[0]
            Entry(e.id, e.kind, twin.name, e.region, e.quality, e.year, e.cat, twin.bare, if (e.number > 0) e.number else twin.number)
        }
    }

    /**
     * "PL - DIUNA (2021)" and "Diuna (2021)" from a Polish category are one full name: providers differ in labels and in where they
     * write the year. Such names get a common [Entry.bare]. Another spelling or another language still stands for something else, and
     * an unmarked name joins the marked ones only when all of them are in one language.
     */
    private fun named(all: List<Entry>): List<Entry> {
        class Full(val title: String, val region: String)
        val full = HashMap<String, Full>()
        fun place(e: Entry) = "${e.kind}:${e.year}:${e.bare}"
        for ((at, same) in all.filter { it.kind != Kind.LIVE && it.bare.isNotEmpty() }.groupBy(::place)) {
            val title = same.map { Names.norm(it.name) }.distinct().singleOrNull() ?: continue
            if (title.isNotEmpty()) full[at] = Full("${same[0].kind}:${same[0].year}:$title", same.map { it.region }.filter { it.isNotEmpty() }.distinct().singleOrNull() ?: "")
        }
        val languages = full.values.groupBy({ it.title }, { it.region }).mapValues { (_, r) -> r.filter { it.isNotEmpty() }.distinct() }
        fun group(f: Full) = "${f.title}|${f.region.ifEmpty { languages.getValue(f.title).singleOrNull() ?: "" }}"
        // One of the present names, always the same one, because a manually chosen version is stored under it.
        val common = HashMap<String, String>()
        for (e in all) if (e.kind != Kind.LIVE) full[place(e)]?.let { f -> common.merge(group(f), e.bare) { a, b -> minOf(a, b) } }
        return all.map { e ->
            val bare = (if (e.kind == Kind.LIVE) null else full[place(e)])?.let { common.getValue(group(it)) } ?: e.bare
            if (bare == e.bare) e else Entry(e.id, e.kind, e.name, e.region, e.quality, e.year, e.cat, bare, e.number)
        }
    }

    /** Group key of every item. A film without a year is not merged with one that has it, because it may be a different film. */
    fun keys(items: List<Entry>): Map<Long, String> {
        val all = named(mended(items))
        val loose = titles(all)
        // A provider that has two items with different names in one category considers them different; then only an identical name merges them.
        val split = all.groupBy { loose.getValue(it.id) }.filterValues { v -> v.groupBy { it.cat }.any { (_, same) -> same.distinctBy { it.bare }.size > 1 && same.any { it.number == 0 } } }.keys
        return if (split.isEmpty()) loose else all.associate { e -> loose.getValue(e.id).let { e.id to if (it in split) "$it|${e.bare}" else it } }
    }

    private fun titles(all: List<Entry>): Map<Long, String> {
        val out = byTitle(all)
        // A film or series is merged by the same number or the same full name; a similar title without a number is not enough.
        val groups = all.groupBy { out.getValue(it.id) }.filterValues { v -> v.size > 1 && v[0].kind != Kind.LIVE }
        val fixed = HashMap<Long, String>()
        for ((key, v) in groups) {
            val byName = v.filter { it.number > 0 }.groupBy { it.bare }.mapValues { (_, l) -> l.map { it.number }.distinct().singleOrNull() }
            for (e in v) {
                val number = if (e.number > 0) e.number else byName[e.bare] ?: 0
                fixed[e.id] = if (number > 0) "$key#$number" else "$key|${e.bare}"
            }
            // A single common group keeps the old key, because a manually chosen version is stored under it.
            if (v.map { fixed[it.id] }.distinct().size == 1) v.forEach { fixed.remove(it.id) }
        }
        return if (fixed.isEmpty()) out else out.mapValues { (id, k) -> fixed[id] ?: k }
    }

    private fun byTitle(all: List<Entry>): Map<Long, String> {
        val titles = all.associate { it.id to title(it.kind, it.name) }
        return all.associate { e ->
            val t = titles.getValue(e.id)
            e.id to when {
                t.isEmpty() -> "id:${e.id}"
                e.kind == Kind.LIVE -> "${e.kind}:$t:${e.region}"
                else -> "${e.kind}:$t:${e.year}"
            }
        }
    }

    /** Versions from the best one: chosen manually, Polish, English, then the highest quality up to [playable]. */
    fun order(versions: List<Entry>, chosen: Long = -1, playable: Int = Quality.UHD): List<Entry> = versions.sortedWith(
        compareBy<Entry>({ it.id != chosen }, { when (it.region) { "PL" -> 0; "EN", "UK", "US", "GB" -> 1; else -> 2 } }, { it.quality > playable }, { -it.quality }, { it.id })
    )
}
