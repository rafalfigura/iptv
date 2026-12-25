package pl.szybkatv.data

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import pl.szybkatv.App
import pl.szybkatv.core.Kind
import pl.szybkatv.core.RowOrder
import java.io.File
import java.text.Normalizer

/**
 * Settings that can be carried to another device in a file: what is shown and how, never whose account it is.
 * Accounts appear only as numberless groups of hidden categories; on the other device a group finds its account by similar category names.
 */
class Config private constructor(
    private val values: Map<Field, Any>, private val languages: Set<String>?, private val rows: Map<Int, Rows>, val groups: List<Group>,
) {
    class Bad(message: String) : Exception(message)

    private class Rows(val mode: Int, val own: List<String>?, val pins: List<String>, val off: List<String>)

    /** Hidden categories of one account as "kind:raw name"; [print] holds hashes of all its categories. [source] is set only in the copy for undoing. */
    class Group(val hidden: Set<String>, val print: Set<Int>, val strict: Boolean, val source: Long = 0)

    /** A number or a switch: where it stands in the file, its key in the app's settings and its name on screen. */
    private class Field(val part: String, val name: String, val key: String, val label: String, val normal: Any, val range: IntRange = 0..0)

    /** What goes to which account; null when it is not certain and somebody has to choose. */
    fun match(app: App): List<Long?> {
        val all = app.db.sources().map { it.id to prints(app.db.categoryKeys(it.id).keys) }
        val best = groups.map { g ->
            val by = all.map { (id, c) -> id to if (c.isEmpty() || g.print.isEmpty()) 0f else c.count { it in g.print }.toFloat() / minOf(c.size, g.print.size) }.sortedByDescending { it.second }
            by.firstOrNull()?.takeIf { it.second >= 0.5f && (by.getOrNull(1)?.second ?: 0f) < it.second * 0.8f }
        }
        // Two groups cannot go to the same account.
        return best.mapIndexed { n, b -> b?.first?.takeIf { id -> best.withIndex().none { (m, o) -> m != n && o?.first == id } } }
    }

    /** What will change, in words; empty when nothing. */
    fun summary(app: App, targets: List<Long?>): String {
        val now = of(app)
        val parts = ArrayList<String>()
        if (languages != null && languages != now.languages) parts += "język treści"
        for ((f, v) in values) if (now.values[f] != v) parts += f.label
        if (rows.any { (t, r) -> now.rows[t].let { it == null || it.mode != r.mode || it.own != r.own || it.pins != r.pins || it.off != r.off } }) parts += "rzędy ekranu głównego"
        val out = ArrayList<String>()
        if (parts.isNotEmpty()) out += "Zmieni się: ${parts.joinToString(", ")}."
        for ((n, g) in groups.withIndex()) {
            val s = targets[n]?.let(app.db::source) ?: continue
            val old = app.db.hiddenKeys(s.id)
            if (old == g.hidden && app.settings.strict(s.id) == g.strict) continue
            val missing = app.db.categoryKeys(s.id).keys.let { here -> g.hidden.count { it !in here } }
            out += "${s.name}: ukryte kategorie ${g.hidden.size}, teraz ${old.size}" + (if (missing > 0) " ($missing nie ma na liście, ukryją się, gdy się pojawią)" else "") +
                (if (g.strict != app.settings.strict(s.id)) if (g.strict) ", tylko pozycje w wybranym języku" else ", także pozycje bez oznaczenia języka" else "") + "."
        }
        return out.joinToString("\n")
    }

    /** All or nothing. On the write thread; afterwards call [App.changed]. */
    fun apply(app: App, targets: List<Long?>, undo: Boolean = false) {
        val s = app.settings
        val before = text(app, copy = true)
        val join = s.join
        fun put() {
            val prefs = HashMap<String, Any?>()
            for ((f, v) in values) prefs[f.key] = v
            if (languages != null) prefs["languages"] = languages
            for ((t, r) in rows) {
                prefs["rowMode$t"] = r.mode; prefs["rowOwn$t"] = r.own?.let { JSONArray(it).toString() }
                prefs["rowPins$t"] = JSONArray(r.pins).toString(); prefs["rowsOff$t"] = JSONArray(r.off).toString()
            }
            val here = app.db.sources().map { it.id }
            val pairs = groups.withIndex().mapNotNull { (n, g) -> targets[n]?.takeIf { it in here }?.let { it to g } }
            app.db.replaceHidden(pairs.associate { (id, g) -> id to g.hidden }) {
                if (!s.put(prefs)) throw java.io.IOException("Nie udało się zapisać ustawień")
                for ((id, g) in pairs) s.setStrict(id, g.strict)
            }
            if (s.join != join) app.db.rejoin()
        }
        val kept = file(app)
        if (!undo) kept.writeText(before)
        try { put() } catch (e: Exception) {
            if (!undo) { parse(before, copy = true).run { apply(app, groups.map { it.source }, undo = true) } }
            throw e
        }
        if (undo) kept.delete()
    }

    companion object {
        const val FORMAT = 1
        const val NAME = "szybka-tv-konfiguracja.json"
        /** In characters; with two thousand hidden categories the file has about a hundred thousand. */
        const val MAX = 600_000
        private const val APP = "szybka-tv"
        private val TYPES = listOf("all" to Query.ANY, "tv" to Kind.LIVE, "movies" to Kind.MOVIE, "series" to Kind.SERIES)
        private val KINDS = TYPES.drop(1)

        private val FIELDS = listOf(
            Field("content", "quality", "quality", "jakość", 0, 0..4), Field("content", "mergeVersions", "join", "łączenie wersji", true),
            Field("content", "adult", "adult", "treści dla dorosłych", false), Field("content", "sort", "sort", "sortowanie", 0, 0..3),
            Field("content", "rowLimit", "rowLimit", "liczba rzędów", 0, 0..1000),
            Field("playback", "autoNext", "autoNext", "następny odcinek", true), Field("playback", "askResume", "askResume", "pytanie o wznowienie", true),
            Field("playback", "subtitleSize", "subtitleSize", "rozmiar napisów", 1, 0..2), Field("playback", "subtitleBox", "subtitleBox", "tło napisów", false),
            Field("other", "refreshHours", "listEvery", "częstotliwość odświeżania", 24, 0..168),
            Field("other", "wikidata", "wikidata", "Wikidata", true), Field("other", "autoUpdate", "autoUpdate", "automatyczne aktualizacje", true),
        )

        private fun file(app: App) = File(app.filesDir, "przed-wczytaniem.json")
        fun canUndo(app: App) = file(app).exists()
        fun undo(app: App) = parse(file(app).readText(), copy = true).run { apply(app, groups.map { it.source }, undo = true) }

        private fun prints(keys: Collection<String>) = keys.mapTo(HashSet()) { Normalizer.normalize(it, Normalizer.Form.NFC).lowercase().hashCode() }

        /** The current settings; reads the database. */
        private fun of(app: App) = parse(text(app, copy = true), copy = true)

        /** The file for another device. [copy] is the one kept in the app for undoing: it also has the account number and nothing left out. */
        fun text(app: App, copy: Boolean = false): String {
            val s = app.settings
            val sources = app.db.sources()
            // A provider could put the viewer's data even into a category name.
            val secrets = if (copy) emptyList() else sources.flatMap { listOf(it.user, it.pass, pl.szybkatv.core.XtreamLogin.baseOf(it.url).substringAfter("://").substringBefore('/').substringBefore(':')) }.filter { it.length >= 4 }
            fun clean(l: Collection<String>) = l.filter { t -> secrets.none { t.contains(it, ignoreCase = true) } && "://" !in t }
            val o = JSONObject().put("app", APP).put("format", FORMAT)
            for ((part, fields) in FIELDS.groupBy { it.part }) o.put(part, JSONObject().also { p -> for (f in fields) p.put(f.name, s.value(f.key, f.normal)) })
            o.getJSONObject("content").put("languages", JSONArray(s.regions.sorted()))
            o.put("rows", JSONObject().also { r -> for ((name, t) in TYPES) r.put(name, JSONObject().put("mode", s.rowMode(t)).put("pinned", JSONArray(clean(s.rowPins(t)))).put("hidden", JSONArray(clean(s.rowsOff(t)))).also { x -> s.rowOwn(t)?.let { x.put("order", JSONArray(clean(it))) } }) })
            o.put("lists", JSONArray().also { a ->
                for (x in sources) {
                    val hidden = app.db.hiddenKeys(x.id); val all = app.db.categoryKeys(x.id).keys
                    if (!copy && hidden.isEmpty() && all.isEmpty()) continue
                    a.put(JSONObject().put("onlyChosenLanguages", s.strict(x.id)).put("print", JSONArray(prints(all + hidden).sorted())).put("hidden", JSONObject().also { h ->
                        for ((name, k) in KINDS) h.put(name, JSONArray(clean(hidden.filter { it.startsWith("$k:") }.map { it.substringAfter(':') }).sorted()))
                    }).also { if (copy) it.put("source", x.id) })
                }
            })
            return if (copy) o.toString() else o.toString(1)
        }

        /** Unknown fields are skipped; anything of a wrong type or out of range rejects the whole file. */
        fun parse(text: String, copy: Boolean = false): Config {
            if (text.length > MAX && !copy) throw Bad("Plik jest za duży")
            if (depth(text) > 12) throw Bad("To nie jest plik konfiguracji Szybkiej TV")
            val o = try { JSONObject(text.trim().removePrefix("\uFEFF")) } catch (e: JSONException) { throw Bad("Plik jest uszkodzony albo niepełny") }
            if (o.opt("app") != APP) throw Bad("To nie jest plik konfiguracji Szybkiej TV")
            val format = o.opt("format") as? Int ?: throw Bad("Brak numeru formatu")
            if (format > FORMAT) throw Bad("Plik jest z nowszej wersji aplikacji. Najpierw ją zaktualizuj.")
            if (format < 1) throw Bad("Nieznany format pliku")
            fun wrong(name: String): Nothing = throw Bad("Zła wartość: $name")
            fun part(from: JSONObject, name: String) = when (val v = from.opt(name)) { null -> null; is JSONObject -> v; else -> wrong(name) }
            fun list(from: JSONObject, name: String, max: Int = 20_000): List<Any>? = when (val v = from.opt(name)) { null -> null; is JSONArray -> if (v.length() > max) wrong(name) else List(v.length()) { v.get(it) }; else -> wrong(name) }
            fun texts(from: JSONObject, name: String) = list(from, name)?.map { (it as? String)?.takeIf { t -> t.length <= 500 } ?: wrong(name) }?.distinct()
            fun flag(from: JSONObject, name: String) = when (val v = from.opt(name)) { null -> false; is Boolean -> v; else -> wrong(name) }

            val values = LinkedHashMap<Field, Any>()
            for (f in FIELDS) when (val v = part(o, f.part)?.opt(f.name)) {
                null -> Unit
                is Boolean -> if (f.normal is Boolean) values[f] = v else wrong(f.name)
                is Int -> if (f.normal is Int && v in f.range) values[f] = v else wrong(f.name)
                else -> wrong(f.name)
            }
            val languages = part(o, "content")?.let { texts(it, "languages") }?.onEach { if (!Regex("[A-Z0-9-]{2,12}").matches(it)) wrong("languages") }?.toSet()
            val rows = part(o, "rows")?.let { r -> TYPES.mapNotNull { (name, t) -> part(r, name)?.let { x ->
                val mode = when (val m = x.opt("mode")) { null -> RowOrder.USED; is Int -> m.takeIf { it in RowOrder.USED..RowOrder.OWN } ?: wrong("mode"); else -> wrong("mode") }
                t to Rows(mode, texts(x, "order"), texts(x, "pinned").orEmpty(), texts(x, "hidden").orEmpty())
            } }.toMap() }.orEmpty()
            val groups = list(o, "lists", 50).orEmpty().map { g ->
                if (g !is JSONObject) wrong("lists")
                val hidden = part(g, "hidden")?.let { h -> KINDS.flatMap { (name, k) -> texts(h, name).orEmpty().map { "$k:$it" } } }.orEmpty()
                Group(hidden.toSet(), list(g, "print").orEmpty().map { it as? Int ?: wrong("print") }.toSet(), flag(g, "onlyChosenLanguages"), if (copy) g.optLong("source") else 0)
            }
            return Config(values, languages, rows, groups)
        }

        /** Nesting outside texts; the parser is recursive, so a file of nothing but brackets would crash the app. */
        private fun depth(s: String): Int {
            var n = 0; var max = 0; var quoted = false; var skip = false
            for (c in s) when {
                skip -> skip = false
                quoted -> if (c == '\\') skip = true else if (c == '"') quoted = false
                c == '"' -> quoted = true
                c == '{' || c == '[' -> if (++n > max) max = n
                c == '}' || c == ']' -> n--
            }
            return max
        }
    }
}
