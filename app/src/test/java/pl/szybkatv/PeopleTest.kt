package pl.szybkatv

import org.junit.Assert.*
import org.junit.Test
import pl.szybkatv.core.People
import pl.szybkatv.core.People.Who
import pl.szybkatv.core.People.Work

class PeopleTest {
    private fun w(name: String, year: Int = 0) = Work(listOf(name), year)

    @Test fun sharedNumberJoins() {
        assertTrue(People.same(Who("Michael Keaton", tmdb = 2232), Who("Michael John Douglas", tmdb = 2232)))
        assertTrue(People.same(Who("A", imdb = "nm1"), Who("B", imdb = "nm1")))
    }
    @Test fun twoPeopleOfTheSameNameStayApart() {
        val works = listOf(w("Obcy", 1979))
        assertFalse(People.same(Who("Jan Nowak", tmdb = 1, works = works), Who("Jan Nowak", tmdb = 2, works = works)))
        assertFalse(People.same(Who("Jan Nowak", imdb = "nm1", works = works), Who("Jan Nowak", imdb = "nm2", works = works)))
        assertFalse(People.same(Who("Jan Nowak", tmdb = 1, works = works), Who("Jan Nowak", works = listOf(w("Diuna", 2021)))))
        assertFalse(People.same(Who("Jan Nowak", tmdb = 1), Who("Jan Nowak")))
    }
    @Test fun nameNeedsCommonTitle() {
        assertTrue(People.same(Who("Michał Żebrowski", tmdb = 5, works = listOf(w("Wiedźmin", 2001))), Who("Michal Zebrowski", works = listOf(w("wiedzmin", 2002)))))
        assertFalse(People.same(Who("X Y", works = listOf(w("Diuna", 1984))), Who("X Y", works = listOf(w("Diuna", 2021)))))
        assertFalse(People.same(Who("X Y", works = listOf(w("Diuna", 1984))), Who("Z Y", works = listOf(w("Diuna", 1984)))))
    }
}
