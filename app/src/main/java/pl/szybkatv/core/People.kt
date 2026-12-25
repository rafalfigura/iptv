package pl.szybkatv.core

/** Joining data about one person from several sources. Two different people with the same name must never be merged. */
object People {
    class Work(val names: List<String>, val year: Int)
    class Who(val name: String, val tmdb: Int = 0, val imdb: String = "", val works: List<Work> = emptyList())

    /**
     * The same person: a common TMDB or IMDb number. A different number in the same service is certainly someone else.
     * When there is nothing to compare, the name and at least one title must match.
     */
    fun same(a: Who, b: Who): Boolean {
        if (a.tmdb > 0 && b.tmdb > 0) return a.tmdb == b.tmdb
        if (a.imdb.isNotEmpty() && b.imdb.isNotEmpty()) return a.imdb == b.imdb
        return fold(a.name) == fold(b.name) && a.works.any { x -> b.works.any { same(x, it) } }
    }

    /** The same title, and the year may differ by one, because sources count the premiere differently. */
    fun same(a: Work, b: Work): Boolean =
        (a.year == 0 || b.year == 0 || Math.abs(a.year - b.year) <= 1) && a.names.map(::fold).toSet().let { s -> b.names.any { fold(it) in s } }

    fun fold(s: String) = Search.foldTitle(Names.norm(s))
}
