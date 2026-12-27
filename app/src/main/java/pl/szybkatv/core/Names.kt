package pl.szybkatv.core

import java.text.Normalizer

object Kind {
    const val LIVE = 0
    const val MOVIE = 1
    const val SERIES = 2
}

object Quality {
    const val UNKNOWN = 0
    const val SD = 1
    const val HD = 2
    const val FHD = 3
    const val UHD = 4
    fun label(q: Int) = when (q) { SD -> "SD"; HD -> "HD"; FHD -> "FHD"; UHD -> "4K"; else -> "" }
}

class NameInfo(val name: String, val norm: String, val region: String, val quality: Int, val year: Int)
class CategoryInfo(val name: String, val region: String, val quality: Int, val adult: Boolean)
class EpisodeInfo(val show: String, val season: Int, val episode: Int, val title: String)

/** Extracts the language, quality, year and clean name from names like "┃PL┃ TVP 1 ᶠᴴᴰ". */
object Names {
    /** Stored in the database for things without a category; [pl.szybkatv.data.Category] shows it in the language of the app. */
    const val NO_CATEGORY = "Bez kategorii"

    private val QUALITY = hashMapOf(
        "8K" to 4, "4K" to 4, "UHD" to 4, "2160P" to 4, "3840P" to 4,
        "FHD" to 3, "1080P" to 3, "1080" to 3, "1080I" to 3, "FULLHD" to 3,
        "HD" to 2, "720P" to 2, "720I" to 2, "SD" to 1, "LQ" to 1,
        "576P" to 1, "576I" to 1, "540P" to 1, "480P" to 1, "480I" to 1, "404P" to 1, "360P" to 1, "288P" to 1, "240P" to 1,
    )
    private val NOISE = hashSetOf(
        "VIP", "VOD", "RAW", "HEVC", "H265", "H264", "H.265", "X265", "X264", "50FPS", "60FPS", "HDR", "HDR10",
        "TV", "LIVE", "ORG", "ORIGINAL", "24/7", "BACKUP",
    )
    private const val SEPARATORS = "|:])}┃│▎▏▌▐║•»>★✦●~"
    private const val DECOR = " |:[({])}┃│▎▏▌▐║•»>★✦●◉~#*=_-.\t\u00A0\uFEFF\u200E\u200F"
    private val YEAR = Regex("""^(19[2-9]\d|20[0-4]\d)$""")
    private val YEAR_TAIL = Regex("""\s+-\s+((?:19[2-9]|20[0-4])\d)$""")
    private val FILE_YEAR = Regex("""\s((?:19[2-9]|20[0-4])\d)\s*$""")
    private val FILE_NOTE = Regex("""(?i)\s*(?:lektor|napisy|dubbing)(?:\s+(?:ai|pl))?\s*$""")
    private val BRACKET = Regex("""[\[({]([^\[\](){}]{1,20})[\])}]""")
    private val ADULT = Regex("""\b(xxx|adults?|porno?|erotyka|erotic|erotica|hentai|onlyfans|playboy|brazzers)\b|(^|\D)18\s?\+|\+\s?18|成人""")
    private val SPACES = Regex("""\s+""")
    private val TOKEN_SPLIT = charArrayOf(' ', '-', '/', '_', ',', '&', '|')

    private val EP_SE = Regex("""(?i)^(.*?)[\s._\-|(\[]*\bS\s?(\d{1,4})\s*[.\-_ ]?\s*EP?\s?(\d{1,4})\b[\s.\-_:|)\]]*(.*)$""")
    private val EP_X = Regex("""^(.*?)[\s._\-(\[]+(\d{1,2})x(\d{2,3})\b[\s.\-_:)\]]*(.*)$""")
    private val EP_CN = Regex("""^(.*?)\s*(?:第\s*(\d{1,2})\s*季)?\s*第\s*(\d{1,4})\s*[集话話]\s*(.*)$""")

    /** Decorative letters (ᴴᴰ, 𝗣𝗟) to plain ones, flag emoji to a country code. */
    fun compat(s: String): String {
        var plain = true
        for (c in s) if (c.code >= 0x2B0 && c.code !in 0x2E80..0x9FFF) { plain = false; break }
        if (plain) return s
        val out = StringBuilder(s.length + 4)
        var i = 0
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val n = Character.charCount(cp)
            if (cp in 0x1F1E6..0x1F1FF && i + n < s.length) {
                val cp2 = s.codePointAt(i + n)
                if (cp2 in 0x1F1E6..0x1F1FF) {
                    out.append(' ').append('A' + (cp - 0x1F1E6)).append('A' + (cp2 - 0x1F1E6)).append("| ")
                    i += n + Character.charCount(cp2)
                    continue
                }
            }
            // Modifiers and mathematical symbols: that is where ᴴᴰ, ⁴ᴷ and bold letters come from.
            if (cp in 0x2B0..0x2FF || cp in 0x1D00..0x1DBF || cp in 0x2070..0x209F || cp in 0x2C7C..0x2C7D ||
                cp in 0x1D400..0x1D7FF || cp in 0xFF00..0xFFEF || cp in 0x2460..0x24FF
            ) out.append(Normalizer.normalize(String(Character.toChars(cp)), Normalizer.Form.NFKC)
                .let { if (cp < 0x2100) it.uppercase() else it })
            else out.appendCodePoint(cp)
            i += n
        }
        return out.toString().replace("ᴿ", "R").replace("ᴬ", "A").replace("ᵂ", "W")
    }

    /** Search form: lower case without diacritics. */
    fun norm(s: String): String {
        var ascii = true
        for (c in s) if (c.code > 127) { ascii = false; break }
        val src = if (ascii) s else Normalizer.normalize(s, Normalizer.Form.NFD)
        val sb = StringBuilder(src.length)
        var space = true
        for (c0 in src) {
            val c = when (c0) { 'ł', 'Ł' -> 'l'; 'ø', 'Ø' -> 'o'; 'ß' -> 's'; 'đ', 'Đ' -> 'd'; 'ı' -> 'i'; else -> c0.lowercaseChar() }
            if (c.isLetterOrDigit()) { sb.append(c); space = false }
            else if (Character.getType(c) == Character.NON_SPACING_MARK.toInt() || c == '\'' || c == '’') continue
            else if (!space) { sb.append(' '); space = true }
        }
        if (sb.isNotEmpty() && sb.last() == ' ') sb.setLength(sb.length - 1)
        return sb.toString()
    }

    private val CODEC = setOf("HEVC", "H265", "H264", "X265", "X264", "50FPS", "60FPS", "HDR", "HDR10")

    /** The provider's name without quality marks alone: two identical ones are the same thing in different quality. */
    fun bare(raw: String): String = norm(compat(raw).replace("+", " plus ")).split(' ').filter { it.uppercase().let { u -> u !in QUALITY && u !in CODEC } }.joinToString(" ")

    /** Items like "##### POLSKA #####" are headers, not channels. */
    fun isHeader(raw: String): Boolean {
        val s = raw.trim()
        if (s.length < 5) return false
        fun deco(c: Char) = c in "#=*-_~•●★▬═─━┃|<>"
        return deco(s[0]) && deco(s[1]) && deco(s[s.length - 1]) && deco(s[s.length - 2])
    }

    private class Tags { var region = ""; var quality = 0 }

    private fun applyTokens(text: String, tags: Tags): Boolean {
        var any = false
        var region = tags.region
        var quality = tags.quality
        for (t in text.split(*TOKEN_SPLIT)) {
            if (t.isEmpty()) continue
            any = true
            val q = QUALITY[t.uppercase()]
            val r = Regions.code(t)
            when {
                q != null -> if (quality == 0) quality = q
                r != null -> if (region.isEmpty()) region = r
                t.uppercase() in NOISE -> {}
                else -> return false
            }
        }
        if (any) { tags.region = region; tags.quality = quality }
        return any
    }

    private fun segmentEnd(s: String, from: Int): Int {
        val limit = minOf(s.length, from + 18)
        for (j in from + 1 until limit) {
            val c = s[j]
            if (SEPARATORS.indexOf(c) >= 0) return j
            if (c == '-') {
                if (s[j - 1] == ' ' && (j + 1 >= s.length || s[j + 1] == ' ')) return j
                if (Regions.strongCode(s.substring(from, j)) != null) return j
            }
        }
        return -1
    }

    private fun skipDecor(s: String, from: Int): Int {
        var i = from
        while (i < s.length && DECOR.indexOf(s[i]) >= 0) i++
        return i
    }

    /** Strips successive labels from the start of a name, e.g. "4K-PL | VIP: ". */
    private fun stripPrefix(s: String, tags: Tags): String {
        var i = skipDecor(s, 0)
        if (i >= s.length) return s
        while (true) {
            val end = segmentEnd(s, i)
            if (end < 0) break
            val seg = s.substring(i, end).trim()
            val next = skipDecor(s, end)
            if (next >= s.length) break
            // The title "IT: Welcome to Derry" is not an Italian channel.
            if (seg == "IT" && s[end] == ':' && ITALIAN_TRAP.containsMatchIn(s.substring(next))) break
            if (!applyTokens(seg, tags)) break
            i = next
        }
        // Keep the opening bracket if the name starts with "(500) Days…"
        if (i > 0 && s[i - 1] in "([" && s.indexOf(if (s[i - 1] == '(') ')' else ']', i) > 0) i--
        return s.substring(i)
    }

    private val ITALIAN_TRAP = Regex("""(?i)^(welcome|chapter|rozdzia|witajcie|witamy)""")

    /** [hint] is the country given separately by the playlist, e.g. in tvg-id. */
    fun parse(raw: String, kind: Int, category: CategoryInfo? = null, hint: String = ""): NameInfo {
        val tags = Tags()
        var s = stripPrefix(compat(raw).trim(), tags)
        var year = 0
        // "Ciezkie_Czasy_1975", "3_from_Hell_2019Lektor_AI": a file name instead of a title.
        if (kind != Kind.LIVE && '_' in s && ' ' !in s) {
            var t = s.replace('_', ' ')
            FILE_NOTE.find(t)?.takeIf { it.range.first > 0 }?.let { if (tags.region.isEmpty()) tags.region = "PL"; t = t.substring(0, it.range.first) }
            FILE_YEAR.find(t)?.let { year = it.groupValues[1].toInt(); t = t.substring(0, it.range.first) }
            s = t.trim().ifEmpty { s }
        }
        if (s.indexOf('(') >= 0 || s.indexOf('[') >= 0 || s.indexOf('{') >= 0) {
            val t = BRACKET.replace(s) { m ->
                val inner = m.groupValues[1].trim()
                if (YEAR.matches(inner)) { year = inner.toInt(); " " }
                else if (applyTokens(inner, tags)) " " else m.value
            }.trim()
            if (t.isNotEmpty()) s = t
        }
        if (kind != Kind.LIVE && year == 0) YEAR_TAIL.find(s)?.let {
            year = it.groupValues[1].toInt()
            s = s.substring(0, it.range.first)
        }
        // The endings "FHD" and "HEVC" become a quality badge.
        while (true) {
            val cut = s.trimEnd().lastIndexOf(' ')
            if (cut <= 0) break
            val last = s.trimEnd().substring(cut + 1)
            val up = last.uppercase()
            val q = if (last == up || last.length > 3) QUALITY[up] else null
            if (q != null && up != "1080") { if (tags.quality == 0) tags.quality = q }
            else if (!(kind == Kind.LIVE && up in NOISE && up != "TV" && up != "LIVE" && up != "ORIGINAL")) break
            s = s.substring(0, cut)
        }
        s = SPACES.replace(s, " ").trim(' ', '-', '|', ':', '_', '┃', '│')
        if (s.isEmpty()) s = raw.trim()

        var region = tags.region
        if (region.isEmpty() && kind == Kind.LIVE) {
            region = Regions.strongCode(s.substringBefore(' ')) ?: Regions.strongCode(s.substringAfterLast(' ')) ?: ""
        }
        val n = norm(s)
        if (region.isEmpty() && (n.contains("lektor") || n.contains("dubbing pl") || n.contains("napisy pl"))) region = "PL"
        if (region.isEmpty()) region = hint
        if (region.isEmpty()) region = category?.region.orEmpty()
        if (region.isEmpty()) region = Regions.byScript(s)
        val quality = if (tags.quality != 0) tags.quality else category?.quality ?: 0
        return NameInfo(s, n, region, quality, year)
    }

    fun category(raw: String): CategoryInfo {
        val text = compat(raw).trim()
        val tags = Tags()
        var shown = stripPrefix(text, tags)
        for (m in BRACKET.findAll(shown)) applyTokens(m.groupValues[1].trim(), tags)
        val tokens = shown.split(*TOKEN_SPLIT).map { it.trim { c -> !c.isLetterOrDigit() } }.filter { it.isNotEmpty() }
        if (tags.quality == 0) tags.quality = tokens.firstNotNullOfOrNull { QUALITY[it.uppercase()] } ?: 0
        // "Sci-Fi" is not Finland.
        val n = norm(text)
        if (tags.region.isEmpty() && "sci fi" !in n) {
            tags.region = n.split(' ').firstNotNullOfOrNull { Regions.word(it) }
                ?: Regions.hanWord(text)
                ?: tokens.firstNotNullOfOrNull { Regions.strongCode(it) }
                ?: (if (tokens.size > 1) Regions.code(tokens.last()) else null)
                ?: Regions.byScript(text)
        }
        shown = SPACES.replace(shown, " ").trim { it in DECOR && it !in "()[]." }
        return CategoryInfo(shown.ifEmpty { raw.trim().ifEmpty { NO_CATEGORY } }, tags.region, tags.quality, ADULT.containsMatchIn(text.lowercase()))
    }

    fun episode(name: String): EpisodeInfo? {
        EP_SE.find(name)?.let { return ep(it, name) }
        EP_X.find(name)?.let { return ep(it, name) }
        if (name.indexOf('第') >= 0) EP_CN.find(name)?.let { return ep(it, name) }
        return null
    }

    private fun ep(m: MatchResult, name: String): EpisodeInfo? {
        val (show, s, e, rest) = m.destructured
        if (show.isBlank()) return null
        return EpisodeInfo(show.trim(' ', '-', '|', '.', '_'), s.toIntOrNull() ?: 1, e.toIntOrNull() ?: return null, rest.trim().ifEmpty { "" })
    }
}
