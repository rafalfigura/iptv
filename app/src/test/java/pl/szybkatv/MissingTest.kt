package pl.szybkatv

import android.database.sqlite.SQLiteDatabase
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Names
import pl.szybkatv.data.*
import java.io.File

/** Nothing on the playlist may disappear without a reason. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MissingTest {
    private val context = RuntimeEnvironment.getApplication()
    private fun q(kind: Int = Query.ANY, vararg regions: String) = Query(kind, Query.ALL, regions.toSet(), 0, 0, false)
    private fun fill(db: Db, vararg n: String) {
        val id = db.addSource("t", false, "file:t.m3u", "", "", "")
        File(Source.dir(context).apply { mkdirs() }, "t.m3u").writeText("#EXTM3U\n" + n.withIndex().joinToString("") { (i, s) -> val (g, name) = s.split(";"); "#EXTINF:-1 group-title=\"$g\",$name\nhttp://h/${if (g.startsWith("Film")) "movie/$i.mp4" else "$i.ts"}\n" })
        Importer(context, db) {}.run(db.source(id)!!)
    }

    @Test fun languageFilterKeepsUnmarkedAndMultilingual() {
        val db = Db(context)
        fill(db, "Filmy NF;Dark", "Filmy NF;1899", "Filmy PL;PL: Rejs", "Filmy DE;DE: Das Boot", "Filmy MULTI;Lupin")
        val names = db.items(db.ids(q(Kind.MOVIE, "PL")).toList()).map { it.name }.toSet()
        assertTrue(names.toString(), names.containsAll(listOf("Dark", "1899", "Rejs", "Lupin"))); assertFalse("Das Boot" in names)
        assertEquals(5, db.ids(q(Kind.MOVIE)).size)
        assertEquals("nowa instalacja pokazuje wszystko", emptySet<String>(), Settings(context).regions)
    }

    @Test fun differentNamesInOneCategoryStaySeparate() {
        val db = Db(context)
        fill(db, "PL 24/7;24/7 Sasiedzi", "PL 24/7;VIP: Sasiedzi", "PL 24/7;Sasiedzi [backup]", "PL 24/7;Sasiedzi 2", "PL 24/7;Miodowe Lata HD", "PL 24/7;Miodowe Lata FHD",
            "PL Sport;Eleven 1 HD", "PL Inne;PL: Eleven 1 FHD", "PL Inne;Eleven 1 4K")
        val c = db.categories(q()).associate { it.name to it.count }
        val sizes = db.categories(q()).associate { it.name to db.ids(Query(it.kind, it.id, emptySet(), 0, 0, false)).size }
        assertEquals("liczba przy nazwie to liczba po otwarciu", sizes, c)
        assertEquals(sizes.toString(), 5, sizes.values.first()) // four different names and one channel in two qualities
        assertEquals("miodowe lata", Names.bare("Miodowe Lata ᶠᴴᴰ")); assertNotEquals(Names.bare("Canal+ HD"), Names.bare("Canal HD"))
    }

    @Test fun upgradeFrom3KeepsEverything() = upgrade(3)
    @Test fun upgradeFrom4KeepsEverything() = upgrade(4)
    @Test fun upgradeFrom5KeepsEverything() = upgrade(5)

    private fun upgrade(from: Int) {
        val old = context.getDatabasePath("tv.db").apply { parentFile!!.mkdirs() }
        SQLiteDatabase.openOrCreateDatabase(old, null).use { d ->
            Db.SCHEMA.map { it.replace(",watch INTEGER NOT NULL DEFAULT 0", "") }.map { if ("TABLE item(" !in it || from == 5) it else it.replace(",tmdb INTEGER NOT NULL", "").let { s -> if (from < 4) s.replace(",raw TEXT NOT NULL", "") else s } }.forEach(d::execSQL)
            d.execSQL("INSERT INTO source VALUES(4,'IPTV 7',1,'http://h','u','p','',123)")
            d.execSQL("INSERT INTO source VALUES(5,'IPTV u brata',0,'http://b','','','x',123)"); d.execSQL("INSERT INTO source VALUES(6,'IPTV',0,'http://c','','','',123)")
            d.execSQL("INSERT INTO category VALUES(1,4,0,'PL','PL',0,0)")
            d.execSQL("INSERT INTO item VALUES(1,4,0,1,'TVP 1','tvp 1','PL',2,0,0,0,0,'','5','','4:0:5','','','',''${if (from < 4) "" else ",'PL | TVP 1'"}${if (from == 5) ",0" else ""})")
            d.execSQL("INSERT INTO state VALUES('4:0:5',9,8,7,6,0)")
            d.version = from
        }
        val db = Db(context)
        assertEquals(listOf("TVP 1"), db.items(db.ids(q()).toList()).map { it.name }); assertTrue(db.item(1)!!.fav)
        assertEquals("postęp zostaje", Triple(7L, 6L, false), db.state("4:0:5")); assertFalse(db.item(1)!!.watch)
        assertEquals("lista wczyta się od nowa tylko po zmianie jej kolumn", if (from == 5) 123L else 0L, db.source(4)!!.updated)
        assertEquals("tylko nazwy nadane przez aplikację", listOf("Konto 1", "IPTV u brata", "Konto 2"), db.sources().map { it.name })
        val s = db.source(4)!!; assertEquals(listOf("http://h", "u", "p", ""), listOf(s.url, s.user, s.pass, s.userAgent)); assertEquals("x", db.source(5)!!.userAgent)
        db.setWatch("4:0:5", true); assertTrue(db.item(1)!!.watch)
    }
}

class NamesOnRealListsTest {
    @Test fun categories() {
        assertEquals("", Names.category("VOD SCI-FI").region); assertEquals("FI", Names.category("FI: SPORT").region)
        assertTrue(Names.category("VOD XXX").adult); assertFalse("zwykłe filmy kinowe", Names.category("VOD EROTYCZNE").adult); assertFalse(Names.category("VOD ROMANS").adult)
        assertEquals("", Names.category("SERIALE NETFLIX").region)
    }
    @Test fun fileNames() {
        fun p(s: String, kind: Int = Kind.MOVIE) = Names.parse(s, kind).let { it.name to it.year }
        assertEquals("Ciezkie Czasy" to 1975, p("Ciezkie_Czasy_1975"))
        assertEquals("3 from Hell" to 2019, p("3_from_Hell_2019Lektor_AI")); assertEquals("Bostwo" to 2023, p("Bostwo_2023_Lektor_AI"))
        assertEquals("Hostel 3" to 2011, p("Hostel_3_2011")); assertEquals("Klip" to 2012, p("Klip_2012_NAPISY"))
        assertEquals("Napisy" to 0, p("Napisy")); assertEquals("Rok 1984" to 0, p("Rok 1984"))
        assertEquals("TV_1" to 0, p("TV_1", Kind.LIVE))
    }
}

/** Answers shaped like those of a real account server; the names and numbers are made up. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class XtreamImportTest {
    @org.junit.After fun stop() { Net.guard = { throw java.io.IOException() }; Net.client = { Tunnel.none.client } }

    @Test fun everythingFromServerIsOnScreen() {
        fun cats(vararg n: String) = n.withIndex().joinToString(",", "[", "]") { (i, s) -> """{"category_id":"${i + 1}","category_name":"$s","parent_id":0}""" }
        val live = (1..12).joinToString(",") { """{"num":$it,"name":"24/7 Serial $it","stream_type":"live","stream_id":$it,"stream_icon":"","epg_channel_id":null,"added":"1700000000","category_id":"1","category_ids":[1],"custom_sid":null}""" }
        val notice = """{"num":0,"name":"Zaraz koniec abonamentu!","stream_type":"live","stream_id":0,"stream_icon":"","category_id":"1","category_ids":null}"""
        val shows = (1..40).joinToString(",") { """{"num":$it,"name":"Serial $it","series_id":$it,"cover":${if (it % 5 == 0) "null" else "\"\""},"category_id":${if (it % 2 == 0) "1" else "\"1\""},"category_ids":[1],"backdrop_path":[],"rating":null,"releaseDate":null}""" }
        val answers = mapOf("get_live_categories" to cats("24/7 SERIALE"), "get_live_streams" to "[$notice,$live]", "get_vod_categories" to cats("VOD SCI-FI"),
            "get_vod_streams" to """[{"num":1,"name":"Film (2020)","stream_id":1,"stream_icon":null,"rating":"","tmdb":"77","category_id":"1","category_ids":[1],"container_extension":"mkv"}]""",
            "get_series_categories" to cats("SERIALE NETFLIX"), "get_series" to "[$shows]")
        val s = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        Thread { while (true) { val c = try { s.accept() } catch (e: Exception) { break }
            val action = Regex("action=(\\w+)").find(c.getInputStream().bufferedReader().readLine())?.groupValues?.get(1)
            val b = (answers[action] ?: """{"user_info":{"auth":1,"status":"Active"}}""").toByteArray()
            c.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${b.size}\r\nConnection: close\r\n\r\n".toByteArray() + b); c.close() } }.apply { isDaemon = true }.start()
        Net.guard = {}; Net.client = { okhttp3.OkHttpClient() }
        val db = Db(RuntimeEnvironment.getApplication())
        val id = db.addSource("t", true, "http://127.0.0.1:${s.localPort}", "u", "p", "")
        Importer(RuntimeEnvironment.getApplication(), db) {}.run(db.source(id)!!); s.close()
        assertEquals(77, db.itemsInOrder(db.ids(Query(Kind.MOVIE, Query.ALL, emptySet(), 0, 0, false)).toList()).single().number)
        for ((languages, quality) in listOf(emptySet<String>() to 0, setOf("PL") to 0, emptySet<String>() to 3)) {
            val q = Query(Query.ANY, Query.ALL, languages, quality, 0, false)
            assertEquals(mapOf("24/7 SERIALE" to 12, "VOD SCI-FI" to 1, "SERIALE NETFLIX" to 40), db.categories(q).associate { it.name to it.count })
            assertEquals(emptyList<String>(), db.shrunk(q))
        }
    }
}
