package pl.szybkatv

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import pl.szybkatv.core.Groups
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Stall
import pl.szybkatv.data.*
import java.io.File

class GroupsTest {
    private val g = Groups(listOf(longArrayOf(5, 2), longArrayOf(9, 7, 8)))
    @Test fun oneTilePerGroup() {
        assertArrayEquals(longArrayOf(1, 5, 9), g.merged(longArrayOf(1, 2, 7, 5, 8, 9)))
        assertArrayEquals(longArrayOf(2, 7), g.merged(longArrayOf(2, 8, 7))) // the best of those present, does not disappear
        assertArrayEquals(longArrayOf(8, 2), g.merged(longArrayOf(8, 9, 2), first = true))
        assertArrayEquals(longArrayOf(9, 7, 8), g.versions(8)); assertArrayEquals(longArrayOf(1), g.versions(1))
    }
    @Test fun stallNeedsTenSecondsWithinThirty() {
        val s = Stall()
        for (t in 0..10) assertFalse(s.tick(true, t * 1000L))
        assertTrue(s.tick(true, 10_500))
        s.reset()
        // 5 s of waiting, 28 s of playing, 6 s again: 11 altogether, but not within 30 s.
        for (t in 0..5) assertFalse(s.tick(true, t * 1000L))
        for (t in 6..33) assertFalse(s.tick(false, t * 1000L))
        for (t in 34..40) assertFalse(s.tick(true, t * 1000L))
    }
}

/** Merging versions on a real database. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class VersionTest {
    private val context = RuntimeEnvironment.getApplication()
    private val db = Db(context)
    private val file = File(Source.dir(context).apply { mkdirs() }, "v.m3u")
    private val id = db.addSource("v", false, "file:v.m3u", "", "", "")
    private fun q(kind: Int = Query.ANY, cat: Long = Query.ALL, regions: Set<String> = emptySet()) = Query(kind, cat, regions, 0, 0, false)
    private var n = 0
    private fun load(vararg e: Pair<String, String>) {
        n = 0
        file.writeText("#EXTM3U\n" + e.joinToString("") { (group, name) -> "#EXTINF:-1 group-title=\"$group\",$name\nhttp://h/${if (group.startsWith("Film")) "movie/${n++}.mp4" else "${n++}.ts"}\n" })
        Importer(context, db) {}.run(db.source(id)!!)
    }
    private fun show(q: Query) = db.itemsInOrder(db.ids(q).toList())

    /** Only the provider's TMDB number merges versions in different languages. */
    private fun films() {
        load("Filmy PL" to "PL | Diuna (2021) FHD", "Filmy 4K" to "EN | Diuna (2021) 4K", "Filmy 4K" to "EN | Obcy (1979)", "Filmy PL" to "PL | Diuna (1984)")
        db.writableDatabase.execSQL("UPDATE item SET tmdb=438631 WHERE year=2021"); db.rejoin()
    }

    @Test fun languagesWithoutNumberStaySeparate() {
        load("Filmy PL" to "PL | Diuna (2021) FHD", "Filmy 4K" to "EN | Diuna (2021) 4K", "Filmy PL" to "PL | Diuna (2021) 4K")
        assertEquals(listOf("PL", "EN"), show(q(Kind.MOVIE)).map { it.region })
    }

    @Test fun capitalsMakeNoDifference() {
        load("Filmy PL" to "Żółty łabędź (2021)", "Filmy 4K" to "PL - ŻÓŁTY ŁABĘDŹ (2021)", "Filmy 4K" to "PL - OBCY (1979)")
        assertEquals(2, show(q(Kind.MOVIE)).size); assertEquals(2, db.versions(show(q(Kind.MOVIE)).first().id).size)
    }

    @Test fun oneTileButNothingDisappears() {
        films()
        assertEquals(listOf("PL", "EN", "PL"), show(q(Kind.MOVIE)).map { it.region })
        assertEquals(2, db.groups().versions(show(q(Kind.MOVIE)).first().id).size)
        assertEquals(listOf("EN", "EN"), show(q(Kind.MOVIE, regions = setOf("EN"))).map { it.region })
        val cats = db.categories(q(Kind.MOVIE)); assertEquals(listOf(2, 2), cats.map { it.count })
        for (c in cats) assertEquals(c.count, show(q(Kind.MOVIE, c.id)).size)
    }

    @Test fun duplicatesInsideOneCategoryAreNotCounted() {
        load("Polska" to "PL | TVN HD", "Polska" to "PL | TVN FHD", "Polska" to "PL | TVN 7", "Polska" to "PL | TVN +1")
        assertEquals(3, db.categories(q()).single().count); assertEquals(3, show(q(cat = db.categories(q()).single().id)).size)
        assertEquals(3, show(q())[0].quality) // FHD before HD
        assertEquals(3, db.allCategories(Kind.LIVE).single().first.count)
    }

    @Test fun stateIsSharedAndChoiceSurvivesRefresh() {
        films()
        val (pl, en) = db.itemsInOrder(db.groups().versions(show(q(Kind.MOVIE)).first().id).toList())
        db.setFavourite(en.key, true); db.markPlayed(en.key); db.saveProgress(en.key, 60_000, 600_000)
        assertTrue(db.item(pl.id)!!.fav); assertEquals(60_000, db.item(pl.id)!!.pos); assertEquals(60_000, db.state(pl.key).first)
        assertEquals(listOf(en.id), show(q(cat = Query.RECENT)).map { it.id })
        assertEquals(1, show(q(cat = Query.FAVOURITES)).size); assertEquals(en.id, db.continued(pl.id))
        assertFalse(pl.id in db.unwatched(Kind.MOVIE, q()))
        db.choose(en.id); assertEquals("EN", show(q(Kind.MOVIE)).first().region)
        films(); assertEquals("EN", show(q(Kind.MOVIE)).first().region)
        val again = show(q(Kind.MOVIE)).first(); val other = db.item(db.groups().versions(again.id)[1])!!
        db.setFavourite(other.key, false); assertFalse(db.item(again.id)!!.fav)
        db.forgetPlayed(listOf(other.key)); assertEquals(0, db.item(again.id)!!.pos); assertTrue(show(q(cat = Query.RECENT)).isEmpty())
    }

    @Test fun upgradeNumbersTheGroups() {
        films(); val before = show(q(Kind.MOVIE)).map { it.id }; val versions = db.versions(before[0]).toList(); assertEquals(2, versions.size)
        val sql = db.writableDatabase
        sql.execSQL("DROP INDEX version_n"); sql.execSQL("CREATE TABLE old AS SELECT item,grp,rank FROM version"); sql.execSQL("DROP TABLE version")
        sql.execSQL("CREATE TABLE version(item INTEGER PRIMARY KEY,grp TEXT NOT NULL,rank INTEGER NOT NULL)"); sql.execSQL("INSERT INTO version SELECT * FROM old")
        db.onUpgrade(sql, 7, 8); db.regrouped()
        assertEquals(before, show(q(Kind.MOVIE)).map { it.id }); assertEquals(versions, db.versions(before[0]).toList())
    }

    @Test fun upgradeKeepsListsAndState() {
        films(); val key = show(q(Kind.MOVIE)).first().key; db.setFavourite(key, true)
        val sql = db.writableDatabase
        sql.execSQL("DROP TABLE version"); sql.execSQL("DROP TABLE choice")
        sql.execSQL("CREATE TABLE old AS SELECT id,source,kind,cat,name,norm,region,quality,year,rating,added,neweps,logo,url,ext,key,ua,ref,alt,epg FROM item")
        sql.execSQL("DROP TABLE item"); sql.execSQL("ALTER TABLE old RENAME TO item")
        db.onUpgrade(sql, 2, 6); db.regrouped()
        assertEquals(3, show(q(Kind.MOVIE)).size); assertTrue(show(q(Kind.MOVIE)).first().fav); assertEquals("lista wczyta się od nowa", 0L, db.source(id)!!.updated)
    }
}
