package pl.szybkatv.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import pl.szybkatv.core.Coalescer
import pl.szybkatv.core.DiskCache
import pl.szybkatv.core.EpisodeMatch
import pl.szybkatv.core.EpisodeText
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Names
import pl.szybkatv.core.Search
import pl.szybkatv.R
import pl.szybkatv.Texts
import pl.szybkatv.tr
import java.io.File
import java.io.IOException
import java.net.URLEncoder

/**
 * The Movie Database: covers, Polish descriptions, cast. Every answer and every picture goes to disk,
 * at most 1 GB together. The key goes only to [API]: the long one in a header, the short one in a parameter.
 */
class Tmdb(private val context: Context, private val settings: Settings) {
    private val dir = File(context.cacheDir, "tmdb")
    private val cache: DiskCache = DiskCache(dir, { DiskCache.limitFor(size, dir.usableSpace) })
    private var size = 0L
    private val running = Coalescer<ByteArray?>()
    @Volatile private var pausedUntil = 0L

    /** A rejected key rests for a day, so as not to keep asking. */
    val enabled get() = settings.tmdbToken.isNotEmpty() && System.currentTimeMillis() - settings.tmdbBad >= DiskCache.DAY

    enum class Check { WORKS, REJECTED, UNKNOWN }

    private fun note(e: Exception) { (context as? pl.szybkatv.App)?.errors?.add(Errors.Area.IMAGES, tr(R.string.tmdb_failed), e) }

    /** Asks TMDB about the key itself, through the tunnel. */
    fun check(key: String): Check = try { ask("/configuration", key).close(); Check.WORKS } catch (e: HttpError) { if (e.code == 401) Check.REJECTED else Check.UNKNOWN } catch (e: IOException) { Check.UNKNOWN }

    /** An empty [key] removes the key. */
    fun use(key: String) { settings.tmdbToken = key; settings.tmdbBad = 0; pausedUntil = 0 }

    private fun ask(path: String, key: String): java.io.InputStream {
        val short = SHORT.matches(key)
        return Net.open(API + path + if (short) (if ('?' in path) "&" else "?") + "api_key=" + key else "", timeout = 10_000, bearer = if (short) "" else key, allow = { it.startsWith("$API/") })
    }
    fun used() = cache.used()
    fun clear() = cache.clear()

    /** Cache key: the path and parameters in a fixed order, never the TMDB key. */
    private fun api(path: String, params: Map<String, String>, ttl: Long, strict: Boolean = false): JSONObject? {
        if (!enabled) return null
        val key = key(path, params)
        fun get() = cached(key, { b -> if (isEmpty(b)) DiskCache.DAY else ttl }, strict) { ask(key, settings.tmdbToken).use { it.readBytes() } }
        val bytes = get() ?: return null
        return try { JSONObject(bytes.toString(Charsets.UTF_8)) } catch (e: JSONException) { cache.remove(key); null }
    }

    private fun isEmpty(b: ByteArray) = b.size < 400 && "\"total_results\":0" in b.toString(Charsets.UTF_8)

    /** With [strict] network trouble is an exception, and null means that the server certainly does not have it. */
    private fun cached(key: String, ttl: (ByteArray) -> Long, strict: Boolean = false, fetch: () -> ByteArray): ByteArray? = running.run(key) {
        val hit = cache.get(key)
        if (hit?.fresh == true) return@run hit.bytes
        if (System.currentTimeMillis() < pausedUntil) return@run hit?.bytes ?: if (strict) throw IOException(tr(R.string.tmdb_pause)) else null
        try {
            fetch().also { size = cache.used(); cache.put(key, it, ttl(it)) }
        } catch (e: HttpError) {
            // Refusals are not stored; with a request limit we wait as long as the server says.
            if (e.code == 429) pausedUntil = System.currentTimeMillis() + e.retryAfter.coerceIn(1, 600) * 1000
            if (e.code == 401) settings.tmdbBad = System.currentTimeMillis()
            if (!strict && e.code != 404) note(e)
            hit?.bytes ?: if (strict && e.code != 404) throw e else null
        } catch (e: Vpn.Blocked) {
            hit?.bytes ?: throw e
        } catch (e: IOException) {
            if (!strict) note(e)
            hit?.bytes ?: if (strict) throw e else null
        }
    }

    fun image(path: String, size: String, loaded: () -> Unit = {}): ByteArray? =
        cached("img:$size$path", { DiskCache.KEEP }, strict = true) { Net.open("$IMG$size$path", timeout = 5_000, whole = 15_000).use { it.readBytes() }.also { loaded() } }

    /** A picture from a playlist address, in the same cache. The key goes to disk only as a hash, and a missing file is remembered for a day. */
    fun foreign(url: String, cancel: (() -> Unit) -> Unit, loaded: () -> Unit): ByteArray? {
        if (cache.get("bad:$url")?.fresh == true) return null
        return running.run("url:$url") {
            val hit = cache.get("url:$url")
            if (hit?.fresh == true) return@run hit.bytes
            try {
                val b = Net.open(url, timeout = 5_000, whole = 15_000, cancel = cancel).use { it.readBytes() }
                loaded(); size = cache.used(); cache.put("url:$url", b, 30 * DiskCache.DAY); b
            } catch (e: HttpError) {
                if (e.code != 404 && e.code != 410) hit?.bytes ?: throw e
                else { cache.put("bad:$url", byteArrayOf(0), DiskCache.DAY); null }
            }
        }
    }

    /** What came from [url] is not a picture. */
    fun broken(url: String) { cache.remove("url:$url"); cache.put("bad:$url", byteArrayOf(0), DiskCache.DAY) }

    fun forgetImage(path: String, size: String) = cache.remove("img:$size$path")

    // --- questions ---

    private val junk = Regex("""(?i)\b(lektor|napisy|dubbing|pl|multi|audio|hd|4k|cam)\b|\[[^\]]*\]""")

    /** TMDB number of the item and the cover path; null when it is not certain to be the same title. */
    fun find(kind: Int, name: String, year: Int): Pair<Int, String>? {
        for (o in results(kind, name, year) ?: return null) {
            val y = year(o)
            if (!fits(o, name) || year > 0 && y > 0 && Math.abs(y - year) > 1) continue
            return o.optInt("id") to o.text("poster_path")
        }
        return null
    }

    /** A cover ([wide]: a horizontal still), but only for a certain hit: a plain colour is better than a picture from another film. */
    fun picture(kind: Int, name: String, year: Int, wide: Boolean, number: Int = 0): String {
        val field = if (wide) "backdrop_path" else "poster_path"
        if (number > 0) byNumber(kind, number, true)?.text(field)?.takeIf { it.isNotEmpty() }?.let { return it }
        val found = results(kind, name, year, true)?.filter { fits(it, name) } ?: return ""
        val one = sure(found.map(::year), year)
        return if (one < 0) "" else found[one].text(field)
    }

    /** Season stills by number and all episodes of a series; one question per season, then from memory. */
    private val stills = java.util.concurrent.ConcurrentHashMap<String, Map<Int, String>>()
    private val shows = java.util.concurrent.ConcurrentHashMap<Int, List<EpisodeMatch.Ep>>()

    /** A season that does not exist is an empty list, and network trouble is an exception, so nothing is remembered then. */
    private fun season(show: Int, season: Int, language: String = TITLES) =
        api("/tv/$show/season/$season", mapOf("language" to language), 7 * DiskCache.DAY, strict = true)?.optJSONArray("episodes")?.objects().orEmpty()

    private fun episodes(show: Int): List<EpisodeMatch.Ep> = shows[show] ?: run {
        val numbers = byNumber(Kind.SERIES, show, true)?.optJSONArray("seasons")?.objects().orEmpty().map { it.optInt("season_number") }.filter { it > 0 }
        val all = numbers.flatMap { s -> season(show, s).map { EpisodeMatch.Ep(s, it.optInt("episode_number"), it.text("name"), it.text("still_path")) } }
        if (shows.size > 50) shows.clear()
        all.also { if (shows.put(show, it) == null) android.util.Log.i("SzybkaTV", "Kadry z TMDB: cały serial, sezonów ${numbers.size}, odcinków ${it.size}") }
    }

    /**
     * An episode still or nothing. When the season has as many episodes on the playlist ([count]) as in TMDB, the number is enough. Otherwise the playlist
     * has probably merged seasons: then an unambiguous [title], and without it the running number, if the totals are the same ([total]).
     */
    fun still(show: Int, season: Int, number: Int, count: Int, total: Int, title: String): String {
        val key = "$show:$season:$count"
        val map = stills[key] ?: run {
            val all = season(show, season)
            if (stills.size > 200) stills.clear()
            stillsOf(all, count).also {
                if (stills.put(key, it) == null) android.util.Log.i("SzybkaTV", "Kadry z TMDB: sezon $season, na liście $count, w TMDB ${all.size}, pasuje ${it.size}")
            }
        }
        if (map.isNotEmpty()) return map[number].orEmpty()
        if (season == 0 || total == 0 && EpisodeMatch.fold(title).isEmpty()) return ""
        val all = episodes(show)
        return (EpisodeMatch.byTitle(all, title) ?: EpisodeMatch.byNumber(all, number, total))?.still.orEmpty()
    }

    /** Description and the line with the date and length. Only when the season has as many episodes on the playlist ([count]) as here: otherwise the numbers may mean something else. */
    fun episode(show: Int, season: Int, number: Int, count: Int): Pair<String, String>? {
        val all = season(show, season, tr(R.string.tmdb_language))
        if (all.size != count) return null
        val e = all.firstOrNull { it.optInt("episode_number") == number } ?: return null
        return e.text("overview") to EpisodeText.line(e.text("air_date"), e.optInt("runtime"))
    }

    private fun clean(name: String) = junk.replace(name, " ").replace(Regex("\\s+"), " ").trim().ifEmpty { name }

    private fun fits(o: JSONObject, name: String): Boolean {
        val want = Search.foldTitle(Names.norm(clean(name)))
        return names(o).any { Search.foldTitle(Names.norm(it)) == want }
    }

    private fun results(kind: Int, name: String, year: Int, strict: Boolean = false): List<JSONObject>? {
        val tv = kind == Kind.SERIES
        val params = hashMapOf("query" to clean(name), "language" to TITLES)
        if (year > 0 && !tv) params["year"] = year.toString()
        return api(if (tv) "/search/tv" else "/search/movie", params, 7 * DiskCache.DAY, strict)?.optJSONArray("results")?.objects()
    }

    class About(val plot: String, val line: String, val people: List<Person>, val poster: String)

    /** An item with a number given by the provider; the description and the picture use the same answer. */
    private fun byNumber(kind: Int, id: Int, strict: Boolean = false) = api(if (kind == Kind.SERIES) "/tv/$id" else "/movie/$id",
        mapOf("language" to tr(R.string.tmdb_language), "append_to_response" to "credits"), 30 * DiskCache.DAY, strict)

    fun about(kind: Int, name: String, year: Int, number: Int = 0): About? {
        val o = (if (number > 0) byNumber(kind, number) else null) ?: byNumber(kind, find(kind, name, year)?.first ?: return null) ?: return null
        val genres = o.optJSONArray("genres")?.objects()?.map { it.text("name") }.orEmpty().take(3).joinToString(", ")
        val minutes = o.optInt("runtime")
        val vote = o.optDouble("vote_average", 0.0)
        val cast = o.optJSONObject("credits")?.optJSONArray("cast")?.objects().orEmpty().take(12)
            .map { Person(it.optInt("id"), it.text("name"), it.text("character"), it.text("profile_path")) }
        val line = listOf(genres, if (minutes > 0) "$minutes min" else "", if (vote > 0) "%.1f/10".format(Texts.locale, vote) else "")
            .filter { it.isNotEmpty() }.joinToString("  ·  ")
        return About(o.text("overview"), line, cast, o.text("poster_path"))
    }

    /** Titles and people matching the typed text. */
    fun search(text: String): Pair<List<Title>, List<Person>> {
        val list = api("/search/multi", mapOf("query" to text, "language" to TITLES), 7 * DiskCache.DAY)?.optJSONArray("results")?.objects().orEmpty()
        val titles = list.mapNotNull(::title)
        val want = Search.foldTitle(Names.norm(text))
        val people = list.filter { it.text("media_type") == "person" }
            .filter { want.length > 3 && Search.foldTitle(Names.norm(it.text("name"))).let { n -> n.startsWith(want) || n.substringAfter(' ').startsWith(want) } }
            .sortedByDescending { it.optDouble("popularity", 0.0) }.map { Person(it.optInt("id"), it.text("name")) }
        return titles to people
    }

    /** A person with their IMDb number and everything they played in. */
    fun person(id: Int): Cast? {
        val o = api("/person/$id", mapOf("language" to TITLES, "append_to_response" to "combined_credits,external_ids"), 30 * DiskCache.DAY) ?: return null
        return Cast(o.text("name"), id, o.optJSONObject("external_ids")?.text("imdb_id").orEmpty(),
            o.optJSONObject("combined_credits")?.optJSONArray("cast")?.objects().orEmpty().mapNotNull(::title))
    }

    private fun title(o: JSONObject): Title? {
        val kind = when (o.text("media_type")) { "movie" -> Kind.MOVIE; "tv" -> Kind.SERIES; else -> return null }
        return Title(names(o), year(o), kind)
    }

    private fun names(o: JSONObject) = listOf("title", "name", "original_title", "original_name").map { o.text(it) }.filter { it.isNotEmpty() }.distinct()
    private fun year(o: JSONObject) = o.text("release_date").ifEmpty { o.text("first_air_date") }.take(4).toIntOrNull() ?: 0

    companion object {
        private const val API = "https://api.themoviedb.org/3"
        private const val IMG = "https://image.tmdb.org/t/p/"
        private val SHORT = Regex("[0-9a-fA-F]{32}")
        private val LONG = Regex("""eyJ[\w-]+\.[\w-]+\.[\w-]+""")

        /** A key pasted with spaces or the word "Bearer"; null when it is certainly not a key. */
        fun clean(text: String): String? = text.replace(Regex("\\s+"), " ").trim().removePrefix("Bearer ").replace(" ", "").takeIf { SHORT.matches(it) || LONG.matches(it) }

        /** Titles are compared with playlists, so their language does not depend on the language of the app: TMDB adds the original one to it. */
        private const val TITLES = "pl-PL"
        const val NOTICE = "This product uses the TMDB API but is not endorsed or certified by TMDB."

        /** Index of the only certain hit among items with the same title, or -1. Without a year on the playlist there must be exactly one title. */
        fun sure(years: List<Int>, year: Int): Int = if (year > 0) years.indexOf(year) else if (years.size == 1) 0 else -1

        /** Episode number and its still; with a different number of episodes the numbers may mean something else, so nothing then. */
        fun stillsOf(all: List<JSONObject>, count: Int): Map<Int, String> =
            if (all.size != count) emptyMap() else all.associate { it.optInt("episode_number") to it.text("still_path") }.filterValues { it.isNotEmpty() }

        fun key(path: String, params: Map<String, String>) =
            path + "?" + params.toSortedMap().entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
    }
}

fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
fun JSONObject.text(k: String) = if (isNull(k)) "" else optString(k).trim()
