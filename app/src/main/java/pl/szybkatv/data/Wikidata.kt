package pl.szybkatv.data

import org.json.JSONException
import org.json.JSONObject
import pl.szybkatv.core.DiskCache
import java.io.IOException
import java.net.URLEncoder

/** Translates titles between languages through Wikidata, e.g. "Skazani na Shawshank" to "The Shawshank Redemption". */
class Wikidata(private val cache: DiskCache) {
    private val api = "https://www.wikidata.org/w/api.php?format=json&action="
    private val film = Regex("""(?i)film|serial|series|movie|miniseri""")

    private fun get(query: String) = load(query, api + query)

    private fun load(query: String, url: String): JSONObject? {
        val hit = cache.get(query)
        val bytes = if (hit?.fresh == true) hit.bytes else try {
            Net.open(url, "SzybkaTV/1.0", 12_000).use { it.readBytes() }.also { cache.put(query, it, 30 * DiskCache.DAY) }
        } catch (e: Vpn.Blocked) { throw e } catch (e: IOException) { hit?.bytes }
        return try { bytes?.let { JSONObject(it.toString(Charsets.UTF_8)) } } catch (e: JSONException) { cache.remove(query); null }
    }

    fun titles(text: String): List<Title> {
        val q = URLEncoder.encode(text, "UTF-8")
        val found = get("wbsearchentities&type=item&limit=10&language=pl&uselang=pl&search=$q")?.optJSONArray("search")?.objects().orEmpty()
            .filter { film.containsMatchIn(it.text("description")) }.take(5)
        if (found.isEmpty()) return emptyList()
        val ids = found.joinToString("%7C") { it.text("id") }
        val all = get("wbgetentities&props=labels%7Caliases%7Cclaims&languages=pl%7Cen%7Cde%7Cfr%7Ces%7Cit&ids=$ids")?.optJSONObject("entities") ?: return emptyList()
        return found.mapNotNull { f ->
            val e = all.optJSONObject(f.text("id")) ?: return@mapNotNull null
            val names = LinkedHashSet<String>()
            e.optJSONObject("labels")?.let { l -> l.keys().forEach { k -> l.optJSONObject(k)?.text("value")?.let(names::add) } }
            e.optJSONObject("aliases")?.let { l -> l.keys().forEach { k -> l.optJSONArray(k)?.objects()?.forEach { names += it.text("value") } } }
            // Original title (P1476) and release date (P577).
            for (o in e.claims("P1476")) o.optJSONObject("value")?.text("text")?.let(names::add)
            val year = e.claims("P577").firstOrNull()?.optJSONObject("value")?.text("time")?.drop(1)?.take(4)?.toIntOrNull() ?: 0
            Title(names.filter { it.isNotEmpty() }.take(16), year, -1)
        }
    }

    /**
     * A person's filmography: by the TMDB number [tmdb] (P4985), and when there is none, by name; then the caller
     * checks whether it is really the same person.
     */
    fun person(name: String, tmdb: Int): Cast? {
        val id = (if (tmdb > 0) byNumber(tmdb) else null) ?: byName(name) ?: return null
        val e = get("wbgetentities&props=labels%7Cclaims&languages=pl%7Cen&ids=$id")?.optJSONObject("entities")?.optJSONObject(id) ?: return null
        fun number(p: String) = e.claims(p).firstOrNull()?.text("value").orEmpty()
        val label = e.optJSONObject("labels")?.let { l -> (l.optJSONObject("pl") ?: l.optJSONObject("en"))?.text("value") }.orEmpty()
        return Cast(label.ifEmpty { name }, number("P4985").toIntOrNull() ?: 0, number("P345"), films(id))
    }

    private fun byNumber(tmdb: Int) = get("query&list=search&srlimit=1&srsearch=haswbstatement:P4985=$tmdb")
        ?.optJSONObject("query")?.optJSONArray("search")?.objects()?.firstOrNull()?.text("title")?.takeIf(ENTITY::matches)

    private fun byName(name: String) = get("wbsearchentities&type=item&limit=10&language=pl&uselang=en&search=${URLEncoder.encode(name, "UTF-8")}")
        ?.optJSONArray("search")?.objects().orEmpty().firstOrNull { actor.containsMatchIn(it.text("description")) }?.text("id")?.takeIf(ENTITY::matches)

    /** Everything with this person in the cast (P161), with Polish, English and original titles. */
    private fun films(id: String): List<Title> {
        val q = "SELECT ?f ?n ?y WHERE{?f wdt:P161 wd:$id.{?f rdfs:label ?n.FILTER(lang(?n)IN(\"pl\",\"en\"))}UNION{?f wdt:P1476 ?n}OPTIONAL{?f wdt:P577 ?d.BIND(YEAR(?d)AS ?y)}}LIMIT 3000"
        val rows = load("sparql:$id", SPARQL + URLEncoder.encode(q, "UTF-8"))?.optJSONObject("results")?.optJSONArray("bindings")?.objects().orEmpty()
        fun JSONObject.v(k: String) = optJSONObject(k)?.text("value").orEmpty()
        return rows.groupBy { it.v("f") }.values.map { r ->
            Title(r.map { it.v("n") }.filter { it.isNotEmpty() }.distinct(), r.mapNotNull { it.v("y").toIntOrNull() }.minOrNull() ?: 0, -1)
        }
    }

    private companion object {
        val ENTITY = Regex("Q\\d+")
        val actor = Regex("(?i)actor|actress|comedian|performer|singer|presenter")
        const val SPARQL = "https://query.wikidata.org/sparql?format=json&query="
    }

    private fun JSONObject.claims(p: String) = optJSONObject("claims")?.optJSONArray(p)?.objects().orEmpty()
        .mapNotNull { it.optJSONObject("mainsnak")?.optJSONObject("datavalue") }
}
