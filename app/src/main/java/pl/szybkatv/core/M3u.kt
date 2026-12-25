package pl.szybkatv.core

import java.io.BufferedReader

class M3uEntry(
    val name: String, val group: String, val logo: String, val url: String,
    val userAgent: String, val referer: String,
    /** Country from tvg-id, e.g. "TVPInfo.pl@SD"; empty when missing. */
    val region: String = "",
    /** Station identifier in the TV guide. */
    val epg: String = "",
    /** Second name from tvg-name, when it differs from the main one. */
    val other: String = "",
)

/** Reads a playlist line by line, so its size does not burden memory. */
object M3u {
    private val VIDEO_EXT = setOf("mp4", "mkv", "avi", "mov", "m4v", "wmv", "flv", "webm", "mpg", "mpeg", "divx")
    private val VOD_GROUP = Regex("""\b(vod|movies?|films?|filmy|kino|cinema|peliculas)\b|电影|影片""")
    private val SERIES_GROUP = Regex("""\b(series|seriale?|serials|tv shows?|dizi)\b|电视剧|剧集|连续剧""")

    /** Returns false when the file does not look like a playlist at all. */
    fun read(reader: BufferedReader, onGuide: (String) -> Unit = {}, onEntry: (M3uEntry) -> Unit): Boolean {
        var name = ""; var group = ""; var logo = ""; var ua = ""; var ref = ""; var region = ""; var epg = ""; var other = ""
        var pending = false
        var found = false
        while (true) {
            val line = (reader.readLine() ?: break).trim().trimStart('\uFEFF')
            if (line.isEmpty()) continue
            if (line[0] == '#') {
                when {
                    line.startsWith("#EXTINF", true) -> {
                        val comma = nameComma(line)
                        val head = if (comma < 0) line else line.substring(0, comma)
                        group = attr(head, "group-title")
                        logo = attr(head, "tvg-logo")
                        ua = attr(head, "user-agent").ifEmpty { attr(head, "http-user-agent") }
                        ref = ""
                        epg = attr(head, "tvg-id")
                        region = regionOf(epg)
                        name = if (comma < 0) "" else line.substring(comma + 1).trim()
                        other = attr(head, "tvg-name")
                        if (name.isEmpty()) name = other
                        pending = true
                        found = true
                    }
                    line.startsWith("#EXTM3U", true) -> attr(line, "x-tvg-url").ifEmpty { attr(line, "url-tvg") }
                        .split(',').map { it.trim() }.filter { it.startsWith("http") }.forEach(onGuide)
                    line.startsWith("#EXTGRP:", true) -> if (group.isEmpty()) group = line.substring(8).trim()
                    line.startsWith("#EXTVLCOPT:http-user-agent=", true) -> ua = line.substringAfter('=').trim()
                    line.startsWith("#EXTVLCOPT:http-referrer=", true) -> ref = line.substringAfter('=').trim()
                }
                continue
            }
            if (!line.contains("://")) { pending = false; continue }
            var url = line
            val pipe = line.indexOf('|')
            if (pipe > 0) {
                url = line.substring(0, pipe)
                for (p in line.substring(pipe + 1).split('&')) {
                    val v = try { java.net.URLDecoder.decode(p.substringAfter('=', ""), "UTF-8") } catch (e: IllegalArgumentException) { p.substringAfter('=', "") }
                    when (p.substringBefore('=').lowercase()) { "user-agent" -> ua = v; "referer", "referrer" -> ref = v }
                }
            }
            if (pending) onEntry(M3uEntry(name.ifEmpty { url.substringAfterLast('/') }, group, logo, url, ua, ref, region, epg, other))
            pending = false
            ua = ""; ref = ""
        }
        return found
    }

    private fun regionOf(id: String): String {
        val tld = id.substringBefore('@').substringAfterLast('.', "")
        return if (tld.length == 2) Regions.code(tld.uppercase()).orEmpty() else ""
    }

    /** The comma before the name lies outside the quotation marks. */
    private fun nameComma(s: String): Int {
        var quoted = false
        for (i in s.indices) {
            if (s[i] == '"') quoted = !quoted
            else if (s[i] == ',' && !quoted) return i
        }
        return s.lastIndexOf(',')
    }

    private fun attr(s: String, key: String): String {
        var from = 0
        while (true) {
            val i = s.indexOf(key, from, ignoreCase = true)
            if (i < 0) return ""
            val v = i + key.length
            val startsClean = i == 0 || s[i - 1] == ' ' || s[i - 1] == '"' || s[i - 1] == '\t'
            if (startsClean && v + 1 < s.length && s[v] == '=') {
                if (s[v + 1] == '"') {
                    val end = s.indexOf('"', v + 2)
                    return if (end < 0) s.substring(v + 2) else s.substring(v + 2, end).trim()
                }
                return s.substring(v + 1).substringBefore(' ')
            }
            from = v
        }
    }

    fun kindOf(e: M3uEntry): Int {
        val path = e.url.substringBefore('?').lowercase()
        if (path.contains("/series/")) return Kind.SERIES
        val file = path.substringAfterLast('/')
        val isFile = file.substringAfterLast('.', "") in VIDEO_EXT
        if (path.contains("/movie/")) return Kind.MOVIE
        val group = e.group.lowercase()
        val live = path.contains("/live/") || file.endsWith(".ts") || file.endsWith(".m3u8")
        if (isFile) return if (Names.episode(e.name) != null) Kind.SERIES else Kind.MOVIE
        if (live) return Kind.LIVE
        if (SERIES_GROUP.containsMatchIn(group) && Names.episode(e.name) != null) return Kind.SERIES
        return if (VOD_GROUP.containsMatchIn(group) && Names.parse(e.name, Kind.MOVIE).year > 0) Kind.MOVIE else Kind.LIVE
    }
}
