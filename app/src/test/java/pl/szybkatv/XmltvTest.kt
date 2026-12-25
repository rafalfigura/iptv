package pl.szybkatv

import org.junit.Assert.*
import org.junit.Test
import pl.szybkatv.core.*

class XmltvTest {
    @Test fun dates() {
        val utc = 1_798_052_400_000L // 2026-12-23 19:00 UTC
        assertEquals(utc, Xmltv.time("20261223190000 +0000")); assertEquals(utc, Xmltv.time("20261223200000 +0100"))
        assertEquals(utc, Xmltv.time("20261223130000 -0600")); assertEquals(utc, Xmltv.time("20261223190000"))
        assertEquals(utc, Xmltv.time("202612231900 +00:00")); assertEquals(0L, Xmltv.time("jutro"))
    }

    @Test fun stationNames() {
        val same = listOf("TVP 1", "TVP1 (1080p)", "PL| TVP 1 HD", "TVP1 (Poland) (720p) [Geo-blocked]")
        assertEquals(1, same.map(Xmltv::match).toSet().size)
        assertNotEquals(Xmltv.match("TVN"), Xmltv.match("TVN +1")); assertNotEquals(Xmltv.match("Polsat Sport 1"), Xmltv.match("Polsat Sport 2"))
        assertNotEquals(Xmltv.match("Canal+ Premium"), Xmltv.match("Canal Premium"))
        assertEquals("tvpinfo.pl", Xmltv.id("TVPInfo.pl@SD"))
    }

    @Test fun reading() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?><!DOCTYPE tv SYSTEM "http://example.invalid/xmltv.dtd"><tv>
            <channel id="A.pl"><display-name>Stacja A</display-name><display-name>A HD</display-name><icon src="x"/></channel>
            <channel id="B"><display-name>B</display-name></channel>
            <programme start="20261223190000 +0000" stop="20261223200000 +0000" channel="A.pl"><title lang="pl">Tom &amp; Jerry</title><desc>Opis</desc><category>x</category></programme>
            <programme start="20261223190000 +0000" stop="20261223200000 +0000" channel="B"><title>Nie</title></programme></tv>"""
        val stations = ArrayList<String>(); val shows = ArrayList<Xmltv.Show>()
        Xmltv.read(xml.byteInputStream(), { id, n -> stations += "$id=${n.joinToString("/")}" }, { id, _, _ -> id == "A.pl" }) { shows += it }
        assertEquals(listOf("A.pl=Stacja A/A HD", "B=B"), stations)
        assertEquals(listOf("Tom & Jerry", "Opis"), shows.single().let { listOf(it.title, it.text) })
        assertEquals(3600_000L, shows[0].stop - shows[0].start)
    }

    @Test fun guideAddressInList() {
        val urls = ArrayList<String>(); var e: M3uEntry? = null
        M3u.read("#EXTM3U url-tvg=\"http://a/x.xml,http://b/y.gz\"\n#EXTINF:-1 tvg-id=\"Q.pl\" tvg-name=\"Kanał Q\",Q\nhttp://h/1.ts\n".reader().buffered(), { urls += it }) { e = it }
        assertEquals(listOf("http://a/x.xml", "http://b/y.gz"), urls); assertEquals("Q.pl", e!!.epg); assertEquals("Kanał Q", e!!.other)
    }

    @Test fun details() {
        val xml = """<tv><programme start="20261223190000 +0000" stop="20261223210000 +0000" channel="A"><title>Diuna</title><category lang="pl">film</category><category>s-f</category>
            <episode-num system="onscreen">E6</episode-num><date>20210915</date><icon src="https://x.example/a.jpg"/></programme>
            <programme start="20261223210000 +0000" stop="20261223220000 +0000" channel="A"><title>Fakty</title></programme></tv>"""
        val l = ArrayList<Xmltv.Show>()
        Xmltv.read(xml.byteInputStream(), { _, _ -> }, { _, _, _ -> true }) { l += it }
        assertEquals(listOf("film", "s-f"), l[0].categories); assertEquals("E6", l[0].episode); assertEquals(2021, l[0].year); assertEquals("https://x.example/a.jpg", l[0].icon)
        assertTrue(l[1].categories.isEmpty() && l[1].episode.isEmpty() && l[1].year == 0 && l[1].icon.isEmpty())
    }
}
