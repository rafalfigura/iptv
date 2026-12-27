package pl.szybkatv.data

import android.content.Context
import org.json.JSONArray
import pl.szybkatv.core.RowOrder

class Settings(context: Context) {
    private val p = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Empty = all languages. The old choice ("regions") no longer applies, because the dialog itself suggested only Polish and most of the playlist disappeared. */
    var regions: Set<String>
        get() = p.getStringSet("languages", emptySet())!!.toSet()
        set(v) = p.edit().putStringSet("languages", v).apply()
    /** The language of the app: a code from [pl.szybkatv.Texts.LANGUAGES]; empty = that of the system. */
    var language: String
        get() = p.getString("language", "")!!.takeIf { it in pl.szybkatv.Texts.LANGUAGES }.orEmpty()
        set(v) = p.edit().putString("language", v).apply()
    /** The language in which descriptions from TMDB were last asked for; before there was a choice, always Polish. */
    var described: String
        get() = p.getString("described", "pl")!!
        set(v) = p.edit().putString("described", v).apply()
    var minQuality: Int
        get() = p.getInt("quality", 0)
        set(v) = p.edit().putInt("quality", v).apply()
    /** Versions of the same title in one tile. */
    var join: Boolean
        get() = p.getBoolean("join", true)
        set(v) = p.edit().putBoolean("join", v).apply()
    var adult: Boolean
        get() = p.getBoolean("adult", false)
        set(v) = p.edit().putBoolean("adult", v).apply()
    /** A picked item is valid only on [day]; the key survives a playlist refresh, the id does not. */
    fun dailyKey(kind: Int, day: String): String? = p.getString("daily$kind", null)?.takeIf { p.getString("dailyDay$kind", "") == day }
    fun setDailyKey(kind: Int, day: String, key: String) = p.edit().putString("daily$kind", key).putString("dailyDay$kind", day).apply()

    /** The type selected on the top bar; [Query.ANY] is everything. */
    var type: Int
        get() = p.getInt("type", Query.ANY)
        set(v) = p.edit().putInt("type", v).apply()
    /** The section where Settings were last left. */
    var section: Int
        get() = p.getInt("section", 0)
        set(v) = p.edit().putInt("section", v).apply()
    var guideUrl: String
        get() = p.getString("guideUrl", GUIDE)!!
        set(v) = p.edit().putString("guideUrl", v).apply()
    /** When any part of the TV guide was last stored. The old key "guideAt" goes away, so that an earlier version, after going back to it, downloads its own guide at once. */
    var guideAt: Long
        get() = p.getLong("guideSaved", 0)
        set(v) = p.edit().putLong("guideSaved", v).remove("guideAt").apply()
    var wikidata: Boolean
        get() = p.getBoolean("wikidata", true)
        set(v) = p.edit().putBoolean("wikidata", v).apply()
    /** A hash of what last went to the launcher rows. */
    var launcherSign: String
        get() = p.getString("launcherSign", "")!!
        set(v) = p.edit().putString("launcherSign", v).apply()
    /** Checking for new versions of the app and the time of the last question. */
    var autoUpdate: Boolean
        get() = p.getBoolean("autoUpdate", true)
        set(v) = p.edit().putBoolean("autoUpdate", v).apply()
    var updateAt: Long
        get() = p.getLong("updateAt", 0)
        set(v) = p.edit().putLong("updateAt", v).apply()
    var subtitleSize: Int
        get() = p.getInt("subtitleSize", 1).coerceIn(0, 2)
        set(v) = p.edit().putInt("subtitleSize", v).apply()
    /** Every how many hours to refresh playlists; 0 = only manually. */
    var listEvery: Int
        get() = p.getInt("listEvery", 24)
        set(v) = p.edit().putInt("listEvery", v).apply()
    /** How many category rows the home screen shows; 0 = all. */
    var rowLimit: Int
        get() = p.getInt("rowLimit", 0)
        set(v) = p.edit().putInt("rowLimit", v).apply()

    /** Row order, separate for each type from the top bar: the mode from [RowOrder], the custom order, pinned and hidden fixed rows. */
    fun rowMode(type: Int) = p.getInt("rowMode$type", if (p.getBoolean("listOrder", false)) RowOrder.LIST else RowOrder.USED).coerceIn(RowOrder.USED, RowOrder.OWN)
    fun setRowMode(type: Int, mode: Int) = p.edit().putInt("rowMode$type", mode).apply()
    fun rowOwn(type: Int): List<String>? = keys("rowOwn$type")
    fun setRowOwn(type: Int, keys: List<String>) = p.edit().putString("rowOwn$type", JSONArray(keys).toString()).apply()
    fun rowPins(type: Int): List<String> = keys("rowPins$type").orEmpty()
    fun setRowPins(type: Int, keys: List<String>) = p.edit().putString("rowPins$type", JSONArray(keys).toString()).apply()
    fun rowsOff(type: Int): List<String> = keys("rowsOff$type").orEmpty()
    fun setRowOff(type: Int, key: String, off: Boolean) = p.edit().putString("rowsOff$type", JSONArray(rowsOff(type) - key + if (off) listOf(key) else emptyList()).toString()).apply()
    fun resetRows(type: Int) = p.edit().putInt("rowMode$type", RowOrder.USED).remove("rowOwn$type").remove("rowPins$type").remove("rowsOff$type").apply()
    private fun keys(name: String): List<String>? = p.getString(name, null)?.let { try { JSONArray(it) } catch (e: org.json.JSONException) { null } }?.let { a -> List(a.length()) { a.optString(it) } }

    /** Any value by its key, for [Config]. */
    fun value(key: String, normal: Any): Any = p.all[key]?.takeIf { it.javaClass == normal.javaClass } ?: normal
    /** Everything at once; false when it could not be stored. A null removes the key. */
    fun put(all: Map<String, Any?>): Boolean = p.edit().run {
        for ((k, v) in all) when (v) {
            null -> remove(k); is Int -> putInt(k, v); is Boolean -> putBoolean(k, v); is String -> putString(k, v)
            is Set<*> -> putStringSet(k, v.map { "$it" }.toSet())
        }
        commit()
    }

    /** History of refresh attempts of one playlist. */
    class Attempts(val fails: Int, val tried: Long, val held: Int, val heldAt: Long)
    private val refresh = context.getSharedPreferences("refresh", Context.MODE_PRIVATE)
    fun attempts(id: Long) = Attempts(refresh.getInt("fails$id", 0), refresh.getLong("tried$id", 0), refresh.getInt("held$id", 0), refresh.getLong("heldAt$id", 0))
    fun setAttempts(id: Long, a: Attempts?) = refresh.edit().run {
        if (a == null) { for (k in listOf("fails", "tried", "held", "heldAt")) remove("$k$id") }
        else { putInt("fails$id", a.fails); putLong("tried$id", a.tried); putInt("held$id", a.held); putLong("heldAt$id", a.heldAt) }
        apply()
    }

    /** A paused playlist stays in the app but nothing connects to it, e.g. when the account has expired. */
    fun paused(id: Long) = refresh.getBoolean("paused$id", false)
    fun setPaused(id: Long, on: Boolean) = refresh.edit().run { if (on) putBoolean("paused$id", true) else remove("paused$id"); apply() }

    /** Accounts switched off by the viewer. */
    fun off(): Set<Long> = marked("paused")

    /** Only items marked with the chosen languages are shown from this account; for playlists full of unmarked foreign items. */
    fun strict(id: Long) = refresh.getBoolean("strict$id", false)
    fun setStrict(id: Long, on: Boolean) = refresh.edit().run { if (on) putBoolean("strict$id", true) else remove("strict$id"); apply() }
    fun strict(): Set<Long> = marked("strict")
    private fun marked(name: String) = refresh.all.keys.mapNotNullTo(HashSet()) { if (it.startsWith(name)) it.substring(name.length).toLongOrNull() else null }

    /** The short mark typed for an account; empty = made from its name. */
    fun tag(id: Long): String = refresh.getString("tag$id", "")!!
    fun setTag(id: Long, tag: String) = refresh.edit().run { if (tag.isEmpty()) remove("tag$id") else putString("tag$id", tag); apply() }

    /** After a playlist is deleted, everything about it disappears. */
    fun forgetSource(id: Long) {
        setAttempts(id, null)
        refresh.edit().remove("paused$id").remove("connections$id").remove("tag$id").remove("strict$id").apply()
        tracks.edit().apply { tracks.all.keys.filter { it.substringAfter(' ').startsWith("$id:") }.forEach(::remove) }.apply()
    }

    /** How many connections at once the account allows; one until the server says otherwise. */
    fun connections(id: Long) = refresh.getInt("connections$id", 1)
    fun setConnections(id: Long, n: Int) = refresh.edit().putInt("connections$id", n).apply()

    /** The next episode starts by itself. */
    var autoNext: Boolean
        get() = p.getBoolean("autoNext", true)
        set(v) = p.edit().putBoolean("autoNext", v).apply()
    /** Whether to ask about resuming; without asking it resumes at once. */
    var askResume: Boolean
        get() = p.getBoolean("askResume", true)
        set(v) = p.edit().putBoolean("askResume", v).apply()

    /** Audio and subtitles chosen manually for one title or series; empty = automatic choice. */
    private val tracks = context.getSharedPreferences("tracks", Context.MODE_PRIVATE)
    fun track(kind: String, key: String): String = tracks.getString("$kind $key", "")!!
    fun setTrack(kind: String, key: String, code: String) = tracks.edit().putString("$kind $key", code).apply()

    var subtitleBox: Boolean
        get() = p.getBoolean("subtitleBox", false)
        set(v) = p.edit().putBoolean("subtitleBox", v).apply()

    /** The TMDB key is kept separately and never goes to the log. */
    private val secret = context.getSharedPreferences("secret", Context.MODE_PRIVATE)
    var tmdbToken: String
        get() = secret.getString("tmdb", "")!!
        set(v) = secret.edit().putString("tmdb", v).apply()

    /** When TMDB rejected the key; 0 when the key works. */
    var tmdbBad: Long
        get() = secret.getLong("tmdbBad", 0)
        set(v) = secret.edit().putLong("tmdbBad", v).apply()

    var sort: Int
        get() = p.getInt("sort", 0)
        set(v) = p.edit().putInt("sort", v).apply()

    companion object {
        /** A free TV guide for Polish stations. */
        const val GUIDE = "https://epg.ovh/pl.gz"
    }
}
