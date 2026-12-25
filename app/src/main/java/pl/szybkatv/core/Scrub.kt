package pl.szybkatv.core

import java.net.URLEncoder

/** The one place that takes addresses, logins, passwords and keys out of texts meant for the error history. */
class Scrub(secrets: Collection<String>) {
    /** Every way a secret may be written in an address or an error message; the longest first, so that no rest of it is left. */
    private val known: List<Regex> = secrets.map { it.trim() }.filter { it.isNotEmpty() }.flatMap(::forms).distinct().sortedByDescending { it.length }
        // A login of one or two characters would otherwise be cut out of the middle of ordinary words.
        .map { if (it.length < 4) Regex("(?<![\\p{L}\\p{N}])${Regex.escape(it)}(?![\\p{L}\\p{N}])", RegexOption.IGNORE_CASE) else Regex(Regex.escape(it), RegexOption.IGNORE_CASE) }

    private fun forms(s: String): List<String> {
        val once = URLEncoder.encode(s, "UTF-8")
        val path = once.replace("+", "%20")
        return listOf(s, once, path, URLEncoder.encode(once, "UTF-8"), URLEncoder.encode(path, "UTF-8"), s.replace(" ", "%20"), every(s), s.replace("/", "\\/")) +
            if (s.length < 4) emptyList() else listOf(base64(s))
    }

    /** Percent signs on every character, also where they are not needed. */
    private fun every(s: String) = s.toByteArray().joinToString("") { "%%%02X".format(it) }
    private fun base64(s: String): String {
        val abc = ('A'..'Z') + ('a'..'z') + ('0'..'9') + '+' + '/'
        val b = s.toByteArray().map { it.toInt() and 255 }
        // Without the padding and the last character, which depend on what comes next.
        return b.chunked(3).joinToString("") { c -> val n = (c[0] shl 16) or ((c.getOrNull(1) ?: 0) shl 8) or (c.getOrNull(2) ?: 0); (0..c.size).joinToString("") { "${abc[n shr (18 - 6 * it) and 63]}" } }.dropLast(1)
    }

    /** For a title or an account name: a dot in it is not yet a server name. */
    fun name(text: String): String {
        var t = URL.replace(if (text.length <= 2000) text else text.take(2000).substringBeforeLast(' ', ""), "[adres]")
        for (k in known) t = k.replace(t, "[ukryte]")
        t = QUERY.replace(t, "[adres]")
        t = V4.replace(t, "[IP]")
        return V6.replace(t) { m -> if ("::" in m.value || m.value.count { it == ':' } > 3) "[IP]" else m.value }
    }

    /** For everything else, e.g. the text of an exception. */
    fun text(text: String): String = HOST.replace(PATH.replace(name(text), "[adres]"), "[adres]")

    private companion object {
        val URL = Regex("""[a-z][a-z0-9+.-]*:(//|\\/\\/|%2F%2F)\S+""", RegexOption.IGNORE_CASE)
        val V4 = Regex("""(?<![\d.])\d{1,3}(\.\d{1,3}){3}(?![\d.]*\d)(:\d+)?""")
        val V6 = Regex("""(?<![\p{L}\p{N}:])[0-9a-f]{0,4}(:[0-9a-f]{0,4}){2,8}(%\w+)?(?![\p{L}\p{N}:])""", RegexOption.IGNORE_CASE)
        /** An address without the beginning: a path or a query. */
        val PATH = Regex("""(?<!\S)["'(]?/\S+""")
        val QUERY = Regex("""\S*\?\S+=\S*|\S+=\S+&\S+""")
        val HOST = Regex("""(?<![\p{L}\p{N}])[\p{L}\p{N}_-]+(\.[\p{L}\p{N}_-]+)*\.\p{L}[\p{L}\p{N}-]+(:\d+)?|\blocalhost\b(:\d+)?""", RegexOption.IGNORE_CASE)
    }
}
