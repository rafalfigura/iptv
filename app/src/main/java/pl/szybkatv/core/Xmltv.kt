package pl.szybkatv.core

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler
import java.io.InputStream
import java.util.Calendar
import java.util.TimeZone
import javax.xml.parsers.SAXParserFactory

/** Reads a TV guide in the XMLTV format as a stream, so the file size does not burden memory. */
object Xmltv {
    class Show(
        val channel: String, val start: Long, val stop: Long, val title: String, val text: String,
        val categories: List<String> = emptyList(), /** Any episode number, as written. */ val episode: String = "", val year: Int = 0, /** Address of a picture. */ val icon: String = "",
    )

    /**
     * [channel] receives the station's identifier and names. [wanted] decides by station and time
     * whether to read the title and description.
     */
    fun read(
        input: InputStream, channel: (id: String, names: List<String>) -> Unit,
        wanted: (id: String, start: Long, stop: Long) -> Boolean, show: (Show) -> Unit,
    ) {
        val handler = object : DefaultHandler() {
            private var id = ""; private var start = 0L; private var stop = 0L
            private var title = ""; private var text = ""
            private var episode = ""; private var year = 0; private var icon = ""
            private val names = ArrayList<String>()
            private val categories = ArrayList<String>()
            private val buffer = StringBuilder()
            private var inside = 0
            private var reading = false

            // The file sometimes points to an external format description; it must not be downloaded.
            override fun resolveEntity(publicId: String?, systemId: String?) = InputSource("".reader())

            override fun startElement(uri: String?, local: String?, qName: String?, a: Attributes) {
                when (val tag = name(local, qName)) {
                    "channel" -> { inside = 1; id = a.getValue("id").orEmpty(); names.clear() }
                    "programme" -> {
                        id = a.getValue("channel").orEmpty()
                        start = time(a.getValue("start").orEmpty()); stop = time(a.getValue("stop").orEmpty())
                        title = ""; text = ""; episode = ""; year = 0; icon = ""; categories.clear()
                        inside = if (start > 0 && wanted(id, start, stop)) 2 else 0
                    }
                    else -> if (inside == 2 && tag == "icon") { if (icon.isEmpty()) icon = a.getValue("src").orEmpty().trim() }
                    else if (inside == 1 && tag == "display-name" || inside == 2 && (tag == "title" && title.isEmpty() || tag == "desc" && text.isEmpty() ||
                            tag == "category" || tag == "episode-num" && episode.isEmpty() || tag == "date" && year == 0)) {
                        reading = true; buffer.setLength(0)
                    }
                }
            }

            override fun characters(ch: CharArray, from: Int, length: Int) { if (reading) buffer.append(ch, from, length) }

            override fun endElement(uri: String?, local: String?, qName: String?) {
                val tag = name(local, qName)
                if (reading) when (tag) {
                    "display-name" -> { names += buffer.toString().trim(); reading = false }
                    "title" -> { title = buffer.toString().replace("\\\"", "\"").trim(); reading = false }
                    "desc" -> { text = buffer.toString().replace("\\\"", "\"").trim(); reading = false }
                    "category" -> { if (categories.size < 8) categories += buffer.toString().trim(); reading = false }
                    "episode-num" -> { episode = buffer.toString().trim(); reading = false }
                    "date" -> { year = buffer.toString().trim().take(4).toIntOrNull()?.takeIf { it in 1900..2100 } ?: 0; reading = false }
                }
                if (tag == "channel") { channel(id, names.toList()); inside = 0 }
                if (tag == "programme") {
                    if (inside == 2 && title.isNotEmpty()) show(Show(id, start, stop, title, text, categories.toList(), episode, year, icon))
                    inside = 0
                }
            }
        }
        SAXParserFactory.newInstance().newSAXParser().parse(input, handler)
    }

    private fun name(local: String?, q: String?) = if (local.isNullOrEmpty()) q.orEmpty() else local

    /** "20261223180000 +0100" to milliseconds; without a zone it is UTC, on error 0. */
    fun time(s: String): Long {
        val t = s.trim()
        val digits = t.takeWhile { it.isDigit() }
        if (digits.length < 12) return 0
        fun n(from: Int, to: Int) = digits.substring(from, to).toInt()
        val c = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        c.clear()
        c.set(n(0, 4), n(4, 6) - 1, n(6, 8), n(8, 10), n(10, 12), if (digits.length >= 14) n(12, 14) else 0)
        val zone = t.substring(digits.length).trim().replace(":", "")
        var offset = 0L
        if (zone.length == 5 && (zone[0] == '+' || zone[0] == '-') && zone.drop(1).all { it.isDigit() }) {
            offset = (zone.substring(1, 3).toInt() * 60 + zone.substring(3, 5).toInt()) * 60_000L
            if (zone[0] == '-') offset = -offset
        }
        return c.timeInMillis - offset
    }

    private val COUNTRY = Regex("""\((poland|polska|pl)\)|\[[^\]]*\]""", RegexOption.IGNORE_CASE)
    private val SKIP = setOf("hd", "fhd", "uhd", "4k", "sd", "tv", "pl", "hevc")

    /** Station name used for comparison: "TVP 1 HD" and "TVP1 (1080p)" give the same, "TVN +1" and "TVN" do not. */
    fun match(name: String): String {
        val clean = Names.parse(COUNTRY.replace(name, " "), Kind.LIVE).name.replace("+", " plus ")
        val all = Names.norm(clean).split(' ')
        return all.filter { it !in SKIP }.ifEmpty { all }.joinToString("")
    }

    /** Identifier without the quality suffix: "TVPInfo.pl@SD" and "tvpinfo.pl" are one station. */
    fun id(s: String) = s.substringBefore('@').trim().lowercase()
}
