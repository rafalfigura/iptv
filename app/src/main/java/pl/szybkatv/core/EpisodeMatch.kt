package pl.szybkatv.core

/** Which TMDB episode matches an episode from the playlist when the playlist puts several seasons into one. Uncertain cases stay unmatched. */
object EpisodeMatch {
    class Ep(val season: Int, val number: Int, val title: String, val still: String)

    private val GENERIC = Regex("""(odcinek|odc|episode|epizod|ep|folge|part|czesc)? ?\d*""")

    /** Title used for comparison; empty when it is only a number, like "Odcinek 14". */
    fun fold(title: String): String = Search.foldTitle(Names.norm(title)).trim().let { if (GENERIC.matches(it)) "" else it }

    /** The only episode with the same title. */
    fun byTitle(all: List<Ep>, title: String): Ep? {
        val want = fold(title)
        return if (want.isEmpty()) null else all.filter { fold(it.title) == want }.singleOrNull()
    }

    /** Number of episodes when the playlist numbers them from 1 without gaps or repeats; otherwise 0. Specials do not count. */
    fun running(episodes: List<Pair<Int, Int>>): Int {
        val n = episodes.filter { it.first != 0 }.map { it.second }.sorted()
        return if (n.isNotEmpty() && n == (1..n.size).toList()) n.size else 0
    }

    /** Number counted across all seasons, only when the playlist and TMDB have the same total of episodes. */
    fun byNumber(all: List<Ep>, number: Int, total: Int): Ep? =
        if (total == 0 || all.size != total) null else all.sortedWith(compareBy({ it.season }, { it.number })).getOrNull(number - 1)
}
