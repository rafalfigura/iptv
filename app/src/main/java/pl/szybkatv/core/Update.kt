package pl.szybkatv.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URI

/** Rules for updates from public releases: where a file may come from and what may be installed. */
object Update {
    private const val REPO = "rafalfigura/iptv"
    const val LATEST = "https://api.github.com/repos/$REPO/releases/latest"
    const val ASSET = "szybka-tv.apk"
    /** The list of earlier versions published with every release; the workflow makes it in .github/release/back.py. */
    const val EARLIER = "back.json"
    const val MAX = 100_000_000L
    const val EVERY = 24 * 3600_000L

    /** A file to download; [sum] is the address of its checksum. */
    class Release(val version: String, val name: String, val url: String, val size: Long, val sum: String)

    /** A release has the tag "v<version>", like "v0.1.0", and the file [ASSET] with its checksum; null when something is missing or the file is somewhere else. */
    fun release(json: String): Release? {
        val o = try { JSONObject(json) } catch (e: JSONException) { return null }
        val version = o.optString("tag_name").removePrefix("v").takeIf { o.optString("tag_name").startsWith("v") && NUMBER.matches(it) } ?: return null
        return file(o, ASSET, version)
    }

    private fun asset(release: JSONObject, name: String): JSONObject? {
        val all = release.optJSONArray("assets") ?: return null
        return (0 until all.length()).mapNotNull(all::optJSONObject).firstOrNull { it.optString("name") == name && it.optString("browser_download_url").startsWith("https://github.com/$REPO/releases/download/") }
    }

    private fun file(release: JSONObject, name: String, version: String): Release? {
        val a = asset(release, name) ?: return null
        val sum = asset(release, "$name.sha256") ?: return null
        return Release(version, name, a.optString("browser_download_url"), a.optLong("size"), sum.optString("browser_download_url"))
    }

    /** The checksum from a file written by sha256sum; null when it is about another file. */
    fun sum(text: String, name: String): String? = Regex("([0-9a-f]{64}) [ *](\\S+)").matchEntire(text.trim())?.takeIf { it.groupValues[2] == name }?.groupValues?.get(1)

    // --- the way back to an earlier version ---

    /**
     * The version code of a release: 0.1.4 is 10400. Android refuses a lower code, so the files for going back from it are 10401 and 10402,
     * still below 0.1.5, which is 10500.
     */
    fun code(version: String): Long? = parts(version)?.takeIf { it[1] < STEP && it[2] < STEP }?.let { (a, b, c) -> ((a * STEP + b) * STEP + c) * STEP }

    /** The release a file with this [code] was published with. After going back from 0.1.4 to 0.1.3 it is still 0.1.4. */
    fun origin(code: Long): String { val n = code / STEP; return "${n / STEP / STEP}.${n / STEP % STEP}.${n % STEP}" }
    private const val STEP = 100L

    fun tagged(version: String) = "https://api.github.com/repos/$REPO/releases/tags/v$version"

    /** An earlier version; [database] is the highest number of the database it can open, [file] is null when it was not published. */
    class Earlier(val version: String, val code: Long, val database: Int, val file: Release?)

    /** The address of the list [EARLIER] in this release. */
    fun list(release: String): String? = try { asset(JSONObject(release), EARLIER)?.optString("browser_download_url") } catch (e: JSONException) { null }

    /** Versions older than [mine] that Android will accept over it, from the newest one. */
    fun earlier(release: String, list: String, mine: Apk): List<Earlier> = try {
        val o = JSONObject(release)
        val all = JSONArray(list)
        (0 until all.length()).mapNotNull(all::optJSONObject).map { Earlier(it.getString("version"), it.getLong("code"), it.getInt("database"), file(o, "szybka-tv-back-to-${it.getString("version")}.apk", it.getString("version"))) }
            .filter { NUMBER.matches(it.version) && it.code > mine.code && newer(mine.version, it.version) }.sortedBy { it.code }
    } catch (e: JSONException) { emptyList() }

    /** Why it is not possible to go back to [to] with a database numbered [database]; null when it is. */
    fun blocked(to: Earlier, database: Int): String? = when {
        to.database < database -> "Wersja ${to.version} nie otworzy obecnej bazy z kontami i historią, więc powrót do niej jest zablokowany."
        to.file == null -> "Wydanie nie ma pliku wersji ${to.version}."
        else -> null
    }

    /** Whether version [a] is higher than [b]; every part counts as a number, so 0.1.10 is higher than 0.1.9. */
    fun newer(a: String, b: String): Boolean {
        val x = parts(a) ?: return false
        val y = parts(b) ?: return true
        return x.indices.firstOrNull { x[it] != y[it] }?.let { x[it] > y[it] } ?: false
    }

    private val NUMBER = Regex("""\d{1,6}\.\d{1,6}\.\d{1,6}""")
    private fun parts(v: String) = if (NUMBER.matches(v)) v.split('.').map(String::toLong) else null

    /** Only https and GitHub servers, also after a redirect. */
    fun trusted(url: String): Boolean {
        val u = try { URI(url) } catch (e: Exception) { return false }
        val host = u.host?.lowercase() ?: return false
        return u.scheme.equals("https", true) && u.userInfo == null && (u.port == -1 || u.port == 443) &&
            (host == "github.com" || host == "api.github.com" || host.endsWith(".githubusercontent.com"))
    }

    fun due(last: Long, now: Long) = last > now || now - last >= EVERY

    class Apk(val name: String, val version: String, val code: Long, /** Hashes of the signing certificates. */ val certs: Set<String>)

    /** Why the file must not be installed; null when it may. */
    fun refusal(mine: Apk, new: Apk?): String? = when {
        new == null -> "Pobrany plik nie jest aplikacją"
        new.name != mine.name -> "Pobrany plik to inna aplikacja"
        mine.certs.isEmpty() || new.certs != mine.certs -> "Plik ma inny podpis niż ta aplikacja"
        new.code == mine.code -> "Masz najnowszą wersję"
        new.code < mine.code -> "Pobrany plik jest starszy niż ta wersja"
        else -> null
    }
}
