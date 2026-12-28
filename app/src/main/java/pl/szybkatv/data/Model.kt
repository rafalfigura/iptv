package pl.szybkatv.data

import android.content.Context
import pl.szybkatv.core.Names
import pl.szybkatv.core.XtreamLogin
import pl.szybkatv.R
import pl.szybkatv.tr
import java.io.File

class Source(
    val id: Long, val name: String, val xtream: Boolean, val url: String,
    val user: String, val pass: String, val userAgent: String, val updated: Long,
) {
    val login get() = XtreamLogin(url, user, pass)

    /** A playlist uploaded as a file (address "file:name") lives in the app's private directory. */
    fun localFile(context: Context): File? =
        if (!xtream && url.startsWith(LOCAL)) safeName(url.substring(LOCAL.length))?.let { File(dir(context), it) } else null

    companion object {
        const val LOCAL = "file:"
        fun dir(context: Context) = File(context.filesDir, "lists")
        /** The file name alone, without leaving the directory. */
        fun safeName(name: String): String? =
            name.takeIf { it.isNotEmpty() && it != "." && it != ".." && '/' !in it && '\\' !in it && '\u0000' !in it }
    }
}

class Category(
    val id: Long, private val stored: String, val count: Int, val kind: Int = -1,
    /** The provider's name, unchanged between refreshes. */ val raw: String = "",
    val hidden: Boolean = false, /** At least half of the items are Polish. */ val polish: Boolean = false,
) {
    /** Asked for each time, because categories are kept in memory also after a change of the language. */
    val name get() = if (stored == Names.NO_CATEGORY) tr(R.string.no_category) else stored
}

class Item(
    val id: Long, val source: Long, val kind: Int, val name: String, val region: String,
    val quality: Int, val year: Int, val rating: Float, val logo: String, val url: String,
    val ext: String, val key: String, val userAgent: String, val referer: String,
    val fav: Boolean, val pos: Long, val dur: Long,
    val added: Long, /** New episodes arrived, not a whole series. */ val newEpisodes: Boolean,
    /** The last watched episode of a series, e.g. "S1 O4". */ val episode: String,
    /** Other titles of the same item, in the order of the search index. */ val others: List<String>,
    /** TMDB number given by the provider; 0 when missing. */ val number: Int = 0,
    /** Fallback pictures for an item with only its own picture, e.g. the series cover for an episode. */ val backup: List<String> = emptyList(),
    /** On the "To watch" list. */ val watch: Boolean = false,
) {
    /** Cover address; when the playlist has none, TMDB looks for it, but only for a visible tile. */
    val cover get() = logo.ifEmpty { tmdb }
    /** Pictures for the big tile from the best one; [wide] prefers a horizontal still, because a vertical poster would have to be cropped a lot. */
    fun pictures(wide: Boolean): List<String> = when {
        kind == pl.szybkatv.core.Kind.LIVE || number < 0 -> listOf(logo) + backup
        wide -> listOf("tmdbw:$kind:$number:$year:$name", logo, tmdb)
        else -> listOf(logo, tmdb)
    }.filter { it.isNotEmpty() }
    val tmdb get() = if (kind == pl.szybkatv.core.Kind.LIVE) "" else "tmdb:$kind:$number:$year:$name"
}

class Episode(
    val season: Int, val number: Int, val title: String, val url: String, val key: String,
    val userAgent: String, val referer: String, val pos: Long, val dur: Long, val seen: Boolean,
    /** When it was last watched; 0 when never. */ val played: Long = 0,
    /** A still from the episode, if the provider gives one. */ val image: String = "",
    /** What it is about. */ val plot: String = "", /** When it was first shown and how long it is. */ val line: String = "",
) {
    /** [played] of an episode watched only as another version of the series. */
    companion object { const val ELSEWHERE = 1L }
}

/** What to show on screen: section, category and filters. */
class Query(
    val kind: Int, val category: Long,
    val regions: Set<String>, val minQuality: Int, val sort: Int, val adult: Boolean,
) {
    fun with(kind: Int) = Query(kind, category, regions, minQuality, sort, adult)

    companion object {
        /** All types together. */
        const val ANY = -1
        const val ALL = -1L
        const val FAVOURITES = -2L
        const val RECENT = -3L
        const val ADDED = -5L
        const val WATCH = -6L
        const val SORT_LIST = 0
        const val SORT_NAME = 1
        const val SORT_NEWEST = 2
        const val SORT_RATING = 3
    }
}
