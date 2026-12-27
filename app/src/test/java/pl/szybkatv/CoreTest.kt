package pl.szybkatv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import pl.szybkatv.core.*

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Words::class)
class CoreTest {
    private fun check(raw: String, kind: Int, name: String, region: String, q: Int = 0, year: Int = 0, cat: String? = null) {
        val i = Names.parse(raw, kind, cat?.let { Names.category(it) })
        assertEquals(raw, listOf(name, region, q, year), listOf(i.name, i.region, i.quality, i.year))
    }

    @Test fun surfsharkAnswer() {
        assertEquals(true, Secured.parse("""{"ip":"192.0.2.1","city":"X","secured":true,"torrent":false}"""))
        assertEquals(false, Secured.parse("""{ "ip": "192.0.2.1", "secured" : false }"""))
        assertNull(Secured.parse("""{"ip":"192.0.2.1","torrent":true}"""))
        assertNull(Secured.parse("""{"secured":"true"}"""))
        assertNull(Secured.parse("""{"secured":true,"x":{"secured":false}}"""))
        assertNull(Secured.parse("<html><body>\"secured\":true,</body></html>"))
        assertNull(Secured.parse(""))
    }

    @Test fun liveNames() {
        check("PL| TVP 1 HD", Kind.LIVE, "TVP 1", "PL", 2)
        check("┃PL┃ Polsat Sport ᶠᴴᴰ", Kind.LIVE, "Polsat Sport", "PL", 3)
        check("[PL] Canal+ Premium 4K HEVC", Kind.LIVE, "Canal+ Premium", "PL", 4)
        check("PL-TVN 24", Kind.LIVE, "TVN 24", "PL")
        check("🇵🇱 Eleven Sports 1", Kind.LIVE, "Eleven Sports 1", "PL")
        check("UK: Sky Sports Main Event FHD", Kind.LIVE, "Sky Sports Main Event", "EN", 3)
        check("4K-DE | RTL", Kind.LIVE, "RTL", "DE", 4)
        check("CCTV-1 综合", Kind.LIVE, "CCTV-1 综合", "CN")
        check("TVP 2", Kind.LIVE, "TVP 2", "PL", 0, 0, "Polska")
        check("HD", Kind.LIVE, "HD", "")
        check("BBC One", Kind.LIVE, "BBC One", "")
    }

    @Test fun movieNames() {
        check("PL - Chłopi (2023)", Kind.MOVIE, "Chłopi", "PL", 0, 2023)
        check("EN - Dune: Part Two (2024) [4K]", Kind.MOVIE, "Dune: Part Two", "EN", 4, 2024)
        check("Blade Runner 2049", Kind.MOVIE, "Blade Runner 2049", "")
        check("2012 (2009)", Kind.MOVIE, "2012", "", 0, 2009)
        check("IT: Chapter Two (2019)", Kind.MOVIE, "IT: Chapter Two", "", 0, 2019)
        check("(500) Days of Summer (2009)", Kind.MOVIE, "(500) Days of Summer", "", 0, 2009)
        check("X-Men - 2000", Kind.MOVIE, "X-Men", "", 0, 2000)
        check("Mission: Impossible", Kind.MOVIE, "Mission: Impossible", "")
        check("Diuna (2021) (PL)", Kind.MOVIE, "Diuna", "PL", 0, 2021)
        check("Diuna Lektor PL", Kind.MOVIE, "Diuna Lektor PL", "PL")
        check("流浪地球 (2019)", Kind.MOVIE, "流浪地球", "CN", 0, 2019)
        check("US", Kind.MOVIE, "US", "")
    }

    @Test fun categories() {
        fun r(s: String) = Names.category(s).region
        assertEquals("PL", r("PL | FILMY 4K")); assertEquals("PL", r("NETFLIX [PL]"))
        assertEquals("PL", r("POLAND VIP")); assertEquals("PL", r("VOD - Polskie filmy"))
        assertEquals("PL", r("|PL| SPORT ᴴᴰ")); assertEquals("PL", r("AMAZON PRIME PL"))
        assertEquals("EXYU", r("EX-YU | SPORT")); assertEquals("CN", r("央视频道"))
        assertEquals("IT", r("MOVIES IT")); assertEquals("", r("ACTION MOVIES"))
        assertEquals("PL", r("波兰 电影")); assertEquals("FILMY 4K", Names.category("PL | FILMY 4K").name)
        assertTrue(Names.category("XXX | VOD").adult); assertTrue(Names.category("FOR ADULTS 18+").adult)
        assertFalse(Names.category("Sport").adult)
    }

    @Test fun headersAndNorm() {
        assertTrue(Names.isHeader("##### POLSKA #####")); assertFalse(Names.isHeader("TVP 1"))
        assertEquals("zolc i lodz", Names.norm("Żółć i Łódź!"))
    }

    @Test fun episodes() {
        val a = Names.episode("Ranczo S02 E05 - Nowe porządki")!!
        assertEquals(listOf("Ranczo", 2, 5, "Nowe porządki"), listOf(a.show, a.season, a.episode, a.title))
        assertEquals(12, Names.episode("Dark 1x12")!!.episode)
        assertEquals("三体", Names.episode("三体 第3集")!!.show)
        assertNull(Names.episode("Ocean's 11"))
    }

    @Test fun playlistFile() {
        val text = "\uFEFF#EXTM3U\n#EXTINF:-1 tvg-name=\"x\" tvg-logo=\"http://l/a.png\" group-title=\"PL, Sport\",PL| Eleven, 1\n" +
            "#EXTVLCOPT:http-user-agent=Foo/1\nhttp://h/live/u/p/1.ts\n" +
            "#EXTINF:-1 group-title=\"Filmy\",Diuna (2021)\nhttp://h/movie/u/p/2.mkv|User-Agent=Bar%2F2\n" +
            "#EXTINF:-1,Ranczo S01E01\nhttp://h/x/3.mp4\n"
        val l = ArrayList<M3uEntry>()
        assertTrue(M3u.read(text.reader().buffered()) { l += it })
        assertEquals(listOf(0, 1, 2), l.map { M3u.kindOf(it) })
        assertEquals("PL| Eleven, 1", l[0].name); assertEquals("PL, Sport", l[0].group)
        assertEquals("http://l/a.png", l[0].logo); assertEquals("Foo/1", l[0].userAgent)
        assertEquals("Bar/2", l[1].userAgent); assertEquals("http://h/movie/u/p/2.mkv", l[1].url)
        assertFalse(M3u.read("<html>403</html>".reader().buffered()) { })
    }

    @Test fun regionFromTvgId() {
        val l = ArrayList<M3uEntry>()
        val text = "#EXTM3U\n#EXTINF:-1 tvg-id=\"TVPInfo.pl@SD\",TVP Info (576i)\nhttp://h/a.m3u8\n#EXTINF:-1,Inny\nhttp://h/b.m3u8\n"
        assertTrue(M3u.read(text.reader().buffered()) { l += it })
        val n = Names.parse(l[0].name, Kind.LIVE, Names.category(l[0].group), l[0].region)
        assertEquals(listOf("TVP Info", "PL", 1), listOf(n.name, n.region, n.quality))
        assertEquals("", l[1].region)
    }

    @Test fun localListName() {
        assertEquals("list.m3u", pl.szybkatv.data.Source.safeName("list.m3u"))
        for (bad in listOf("", ".", "..", "../x", "a/b", "a\\b")) assertNull(bad, pl.szybkatv.data.Source.safeName(bad))
    }

    @Test fun dailyPick() {
        assertNull(Daily.pick(LongArray(0), null))
        assertNull(Daily.pick(longArrayOf(5), 5))
        assertEquals(5L, Daily.pick(longArrayOf(5), null))
        repeat(200) { assertTrue(Daily.pick(longArrayOf(1, 2, 3), 2)!! in listOf(1L, 3L)) }
    }

    @Test fun seeking() {
        assertEquals(-10_000L, Seek.step(false)); assertEquals(30_000L, Seek.step(true))
        assertEquals(30f, Seek.speed(0, 7_200_000)); assertEquals(480f, Seek.speed(9_000, 7_200_000)); assertEquals("krótki film", 30f, Seek.speed(9_000, 60_000)); assertEquals("bez długości", 300f, Seek.speed(9_000, -1))
        (0L..6_000L step 100).map { Seek.speed(it, 7_200_000) }.zipWithNext { x, y -> assertTrue("nie zwalnia", y >= x) }
        assertEquals(0L, Seek.target(5_000, -10_000, 100_000)); assertEquals(97_000L, Seek.target(90_000, 30_000, 100_000))
        assertEquals("0:42", Seek.time(42_500)); assertEquals("1:02:03", Seek.time(3_723_000))
        assertFalse(Seek.canResume(30_000, 600_000)); assertTrue(Seek.canResume(31_000, 600_000))
        assertEquals(listOf(false, true, true), listOf(89L, 90L, 100L).map { Seek.done(it * 6_000, 600_000) }); assertFalse("bez długości", Seek.done(600_000, 0))
        assertTrue(Seek.canResume(534_000, 600_000)); assertFalse(Seek.canResume(540_000, 600_000))
        assertFalse(Seek.canResume(580_000, 600_000)); assertTrue(Seek.canResume(31_000, 0))
    }

    @Test fun interleaving() {
        assertEquals(listOf(1L, 10L, 20L, 2L, 11L, 3L),
            Mix.interleave(listOf(longArrayOf(1, 2, 3), longArrayOf(10, 11), longArrayOf(20))).toList())
        assertEquals(0, Mix.interleave(emptyList()).size)
    }

    @Test fun accountUrl() {
        val x = XtreamLogin.fromM3uUrl("http://srv.tv:8080/get.php?username=ab&password=c%2Bd&type=m3u_plus")!!
        assertEquals("http://srv.tv:8080", x.base); assertEquals("c+d", x.pass)
        assertEquals("http://srv.tv:8080/live/ab/c%2Bd/7.ts", x.live("7"))
        assertNull(XtreamLogin.fromM3uUrl("http://srv.tv/list.m3u"))
        assertEquals("http://a.b:80", XtreamLogin.baseOf(" a.b:80/ "))
    }
}
