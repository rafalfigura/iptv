package pl.szybkatv.core

import pl.szybkatv.Texts

/** The answer of the Surfshark server to whether the public IP address belongs to Surfshark. */
object Secured {
    const val URL = "https://my.surfshark.com/vpn/api/v1/server/user"

    private val field = Regex("\"secured\"\\s*:\\s*(true|false)\\s*[,}]")

    /** true or false only for an unambiguous answer; null means "unknown". */
    fun parse(body: String): Boolean? {
        val text = body.trim()
        if (!text.startsWith("{") || !text.endsWith("}")) return null
        val found = field.findAll(text).map { it.groupValues[1] }.toSet()
        return if (found.size == 1) found.first() == "true" else null
    }

    /** The country in the language of the app; empty when the answer does not name one. */
    fun country(body: String): String = named(text(body, "countryCode"))

    fun named(country: String): String {
        val code = country.uppercase(java.util.Locale.ROOT)
        if (!Regex("[A-Z]{2}").matches(code) || code == "ZZ") return ""
        return java.util.Locale("", code).getDisplayCountry(Texts.locale).takeIf { it != code }.orEmpty()
    }

    /** A text field of the same answer; empty when missing. */
    fun text(body: String, name: String): String =
        Regex("\"$name\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").find(body)?.groupValues?.get(1)?.replace(Regex("""\\u([0-9a-fA-F]{4})""")) { it.groupValues[1].toInt(16).toChar().toString() }?.replace("\\/", "/").orEmpty()
}
