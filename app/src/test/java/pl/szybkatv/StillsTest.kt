package pl.szybkatv

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import pl.szybkatv.core.Kind
import pl.szybkatv.core.EpisodeMatch as M
import pl.szybkatv.data.Episode
import pl.szybkatv.data.Item
import pl.szybkatv.data.Tmdb
import pl.szybkatv.ui.SeasonsView

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class StillsTest {
    private fun tmdb(vararg e: Pair<Int, String?>) = e.map { (n, p) -> JSONObject().put("episode_number", n).put("still_path", p ?: JSONObject.NULL) }
    private fun ep(n: Int, image: String = "") = Episode(2, n, "", "", "k$n", "", "", 0, 0, false, image = image)
    private fun show(number: Int) = Item(1, 1, Kind.SERIES, "Serial", "", 0, 2001, 0f, "http://h/o.jpg", "", "", "k", "", "", false, 0, 0, 0, false, "", emptyList(), number)

    @Test fun matchesByNumberOnlyWhenCountAgrees() {
        val all = tmdb(1 to "/a.jpg", 2 to null, 3 to "/c.jpg")
        assertEquals(mapOf(1 to "/a.jpg", 3 to "/c.jpg"), Tmdb.stillsOf(all, 3))
        assertEquals("inna liczba odcinków: nie zgaduje", emptyMap<Int, String>(), Tmdb.stillsOf(all, 132))
        assertEquals("ten sam odcinek w dwóch wersjach to jeden", 2, SeasonsView.count(listOf(ep(1), ep(1), ep(2))))
    }

    @Test fun ownPictureThenTmdbThenCover() {
        assertEquals(listOf("http://h/1.jpg", "tmdbs:77:2:1:3:9:", "tmdbw:1:77:2001:Serial".replace(":1:", ":${Kind.SERIES}:")), SeasonsView.asItem(ep(1, "http://h/1.jpg"), show(77), 3, 9).pictures(true).take(3))
        assertEquals("bez numeru TMDB od razu okładka", "tmdbw:${Kind.SERIES}:0:2001:Serial", SeasonsView.asItem(ep(1), show(0), 3, 0).pictures(true)[0])
    }

    private val two = listOf(M.Ep(2, 1, "Żółta kartka", "/21"), M.Ep(1, 1, "Spadek", "/11"), M.Ep(1, 2, "Odcinek 2", "/12"), M.Ep(2, 2, "Powrót", "/22"), M.Ep(3, 1, "Powrót", "/31"))

    @Test fun titleMustPointToOneEpisode() {
        assertEquals("/21", M.byTitle(two, "zolta kartka")?.still); assertEquals("/11", M.byTitle(two, "Spadek")?.still)
        assertEquals("dwa takie same", null, M.byTitle(two, "Powrót")); assertEquals("sam numer to nie tytuł", null, M.byTitle(two, "Odcinek 2"))
        assertEquals(null, M.byTitle(two, "")); assertEquals(null, M.byTitle(two, "Inny"))
    }

    @Test fun runningNumbersNeedTheSameTotal() {
        assertEquals(5, M.running((1..5).map { 1 to it } + (0 to 1))); assertEquals("/21", M.byNumber(two, 3, 5)?.still)
        assertEquals("inna suma", null, M.byNumber(two, 3, 6))
        // Ranczo: 132 episodes in season 1 and numbers 131–134 in season 11, so two numbers repeat.
        assertEquals(0, M.running((1..132).map { 1 to it } + (131..134).map { 11 to it })); assertEquals(null, M.byNumber(two, 3, 0))
        assertEquals("sezony numerowane od nowa", 0, M.running(listOf(1 to 1, 1 to 2, 2 to 1)))
    }
}
