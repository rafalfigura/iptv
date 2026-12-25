package pl.szybkatv.core

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder

class XtreamLogin(val base: String, val user: String, val pass: String) {
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
    fun api(action: String = "", extra: String = "") =
        "$base/player_api.php?username=${enc(user)}&password=${enc(pass)}" +
            (if (action.isEmpty()) "" else "&action=$action") + extra
    fun xmltv() = "$base/xmltv.php?username=${enc(user)}&password=${enc(pass)}"
    fun live(id: String, ext: String = "ts") = "$base/live/${enc(user)}/${enc(pass)}/$id.$ext"
    fun movie(id: String, ext: String) = "$base/movie/${enc(user)}/${enc(pass)}/$id.${ext.ifEmpty { "mp4" }}"
    fun episode(id: String, ext: String) = "$base/series/${enc(user)}/${enc(pass)}/$id.${ext.ifEmpty { "mp4" }}"

    companion object {
        /** Adds http://, cuts trailing slashes and the path to a .php file. */
        fun baseOf(input: String): String {
            var s = input.trim()
            if (!s.contains("://")) s = "http://$s"
            s = s.substringBefore('?')
            if (s.endsWith(".php")) s = s.substringBeforeLast('/')
            return s.trimEnd('/')
        }

        /** A playlist link with a user name and password in it is a hidden account. */
        fun fromM3uUrl(url: String): XtreamLogin? {
            if (!url.contains("get.php", true)) return null
            val q = try { URI(url.trim()).rawQuery } catch (e: Exception) { null } ?: url.substringAfter('?', "")
            val p = q.split('&').associate {
                it.substringBefore('=').lowercase() to
                    try { URLDecoder.decode(it.substringAfter('=', ""), "UTF-8") } catch (e: IllegalArgumentException) { it.substringAfter('=', "") }
            }
            val u = p["username"].orEmpty()
            val w = p["password"].orEmpty()
            return if (u.isEmpty() || w.isEmpty()) null else XtreamLogin(baseOf(url), u, w)
        }
    }
}
