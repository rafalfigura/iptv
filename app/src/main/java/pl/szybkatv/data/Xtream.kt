package pl.szybkatv.data

import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import pl.szybkatv.R
import pl.szybkatv.core.EpisodeText
import pl.szybkatv.core.Names
import pl.szybkatv.tr

class Details(val plot: String, val info: String, val episodes: List<Episode>, val cast: List<Person> = emptyList())

/** Data fetched only when somebody opens a film, a series or a channel. */
object Xtream {
    private fun JSONObject.str(k: String) = if (isNull(k)) "" else optString(k).trim()

    fun movie(s: Source, id: String): Details {
        val i = JSONObject(Net.text(s.login.api("get_vod_info", "&vod_id=$id"), s.userAgent)).optJSONObject("info")
            ?: return Details("", "", emptyList())
        return Details(i.str("plot").ifEmpty { i.str("description") }, line(i), emptyList(), cast(i))
    }

    private fun cast(i: JSONObject) = i.str("cast").ifEmpty { i.str("actors") }.split(',').map { it.trim() }.filter { it.isNotEmpty() }.take(12).map { Person(0, it) }

    private fun line(i: JSONObject) = listOf(
        i.str("genre"), i.str("duration"), i.str("director").let { if (it.isEmpty()) "" else tr(R.string.director, it) },
    ).filter { it.isNotEmpty() }.joinToString("  •  ")

    fun series(s: Source, id: String, db: Db): Details = read(s, seriesText(s, id), db)

    /** The answer itself, to be kept for when the server does not respond. */
    fun seriesText(s: Source, id: String): String = Net.turn(s.url, 3_000) { Net.text(s.login.api("get_series_info", "&series_id=$id"), s.userAgent) }

    fun read(s: Source, answer: String, db: Db): Details {
        val root = JSONObject(answer)
        val info = root.optJSONObject("info") ?: JSONObject()
        val out = ArrayList<Episode>()
        // "episodes" can be an object {"1": […]} or an array of arrays.
        val eps = root.opt("episodes")
        if (eps is JSONObject) for (k in eps.keys()) add(eps.optJSONArray(k), k.toIntOrNull() ?: 0, s, out)
        if (eps is JSONArray) for (n in 0 until eps.length()) add(eps.optJSONArray(n), n + 1, s, out)
        // Specials (season 0) at the end. State of all at once, because a series can have hundreds of episodes.
        out.sortWith(compareBy({ it.season == 0 }, { it.season }, { it.number }))
        val keys = out.map { it.key }
        val states = db.states(keys); val played = db.playedAt(keys)
        val all = out.map { e -> states[e.key]?.let { (pos, dur, seen) -> Episode(e.season, e.number, e.title, e.url, e.key, e.userAgent, e.referer, pos, dur, seen, played[e.key] ?: 0, e.image, e.plot, e.line) } ?: e }
        // Numbers only: nothing is fetched from the account server during playback, so it is worth knowing how many stills depend on it.
        val host = android.net.Uri.parse(s.url).host
        android.util.Log.i("SzybkaTV", "Odcinki: ${all.size}, z kadrem ${all.count { it.image.isNotEmpty() }}, w tym z serwera konta ${all.count { it.image.isNotEmpty() && android.net.Uri.parse(it.image).host == host }}")
        return Details(info.str("plot"), line(info), all, cast(info))
    }

    private fun add(list: JSONArray?, season: Int, s: Source, out: MutableList<Episode>) {
        for (n in 0 until (list?.length() ?: 0)) {
            val e = list!!.optJSONObject(n) ?: continue
            val id = e.str("id")
            if (id.isEmpty()) continue
            val key = "${s.id}:e:$id"
            val title = e.str("title")
            val info = e.optJSONObject("info")
            out += Episode(
                e.optInt("season", season), e.optInt("episode_num", n + 1),
                Names.episode(title)?.title ?: title,
                s.login.episode(id, e.str("container_extension")), key, s.userAgent, "", 0, 0, false, image = info?.str("movie_image").orEmpty(),
                plot = info?.let { it.str("plot").ifEmpty { it.str("overview") }.ifEmpty { it.str("description") } }.orEmpty(),
                line = info?.let { EpisodeText.line(it.str("releasedate").ifEmpty { it.str("release_date") }.ifEmpty { it.str("air_date") }, EpisodeText.minutes(it.optInt("duration_secs"), it.str("duration"))) }.orEmpty()
            )
        }
    }

    fun epg(s: Source, streamId: String): List<Programme> {
        val a = JSONObject(Net.text(s.login.api("get_short_epg", "&stream_id=$streamId&limit=3"), s.userAgent))
            .optJSONArray("epg_listings") ?: return emptyList()
        return (0 until a.length()).mapNotNull { n ->
            val o = a.optJSONObject(n) ?: return@mapNotNull null
            val title = try { String(Base64.decode(o.str("title"), Base64.DEFAULT)) } catch (e: IllegalArgumentException) { o.str("title") }
            Programme(title, o.optLong("start_timestamp") * 1000, o.optLong("stop_timestamp") * 1000)
        }
    }
}
