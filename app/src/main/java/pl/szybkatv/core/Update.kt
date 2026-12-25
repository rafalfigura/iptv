package pl.szybkatv.core

import org.json.JSONException
import org.json.JSONObject
import java.net.URI

/** Rules for updates from public releases: where a file may come from and what may be installed. */
object Update {
    private const val REPO = "rafalfigura/iptv"
    const val LATEST = "https://api.github.com/repos/$REPO/releases/latest"
    const val ASSET = "szybka-tv.apk"
    const val MAX = 100_000_000L
    const val EVERY = 24 * 3600_000L

    class Release(val version: String, val url: String, val size: Long)

    /** A release has the tag "v<version>", like "v0.1.0", and the file [ASSET]; null when something is missing or the file is somewhere else. */
    fun release(json: String): Release? {
        val o = try { JSONObject(json) } catch (e: JSONException) { return null }
        val version = o.optString("tag_name").removePrefix("v").takeIf { o.optString("tag_name").startsWith("v") && NUMBER.matches(it) } ?: return null
        val all = o.optJSONArray("assets") ?: return null
        val a = (0 until all.length()).mapNotNull(all::optJSONObject).firstOrNull { it.optString("name") == ASSET } ?: return null
        val url = a.optString("browser_download_url")
        return if (url.startsWith("https://github.com/$REPO/releases/download/")) Release(version, url, a.optLong("size")) else null
    }

    /** Whether version [a] is higher than [b]; every part counts as a number, so 0.1.10 is higher than 0.1.9. */
    fun newer(a: String, b: String): Boolean {
        val x = parts(a) ?: return false
        val y = parts(b) ?: return true
        return x.indices.firstOrNull { x[it] != y[it] }?.let { x[it] > y[it] } ?: false
    }

    private val NUMBER = Regex("""\d{1,6}\.\d{1,6}\.\d{1,6}""")
    private fun parts(v: String) = if (NUMBER.matches(v)) v.split('.').map(String::toInt) else null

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
