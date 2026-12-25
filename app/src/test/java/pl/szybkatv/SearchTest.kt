package pl.szybkatv

import org.junit.Assert.*
import org.junit.Test
import pl.szybkatv.core.*

class SearchTest {
    private fun rank(q: String, vararg titles: String) = Search.score(Search.Text(q), Search.index(titles.map(Names::norm))).rank

    @Test fun relevanceOrder() {
        assertEquals(Search.EQUAL, rank("diuna", "Diuna"))
        assertEquals(Search.STARTS, rank("diuna", "Diuna: Część druga"))
        assertEquals(Search.ORDER, rank("władca król", "Władca Pierścieni: Powrót króla"))
        assertEquals(Search.ANY, rank("króla władca", "Władca Pierścieni: Powrót króla"))
        assertEquals(Search.FUZZY, rank("matrks", "Matrix"))
        val s = Search.score(Search.Text("dune part two"), Search.index(listOf("diuna czesc druga", "dune part two")))
        assertEquals(listOf(Search.EQUAL, 1), listOf(s.rank, s.title))
    }

    @Test fun polishSpelling() {
        assertEquals(Search.EQUAL, rank("krzyzacy", "Krzyżacy")); assertEquals(Search.EQUAL, rank("kżyżacy", "Krzyżacy"))
        assertEquals(Search.EQUAL, rank("hlopi", "Chłopi")); assertEquals(Search.EQUAL, rank("krul lew", "Król Lew"))
        assertEquals(Search.EQUAL, rank("krol lew", "Król Lew"))
    }

    @Test fun numbersAndJoinedWords() {
        assertEquals(Search.EQUAL, rank("rocky 2", "Rocky II")); assertEquals(Search.EQUAL, rank("rocky ii", "Rocky 2"))
        for (q in listOf("spiderman", "spider man", "spider-man")) for (t in listOf("Spiderman", "Spider Man", "Spider-Man")) assertEquals("$q/$t", Search.EQUAL, rank(q, t))
        assertTrue("spiderman" in Search.index(listOf("spider man no way home")))
        assertTrue(Search.Text("bolek i l").words[1].matches("i"))
        // An unfinished "v" is also the start of a word, not only a five.
        assertTrue(Search.Text("henry v").words[1].let { it.matches("5") && it.matches("viii") })
    }

    @Test fun typos() {
        assertEquals(1, Search.distance("matrks", "matriks", 1, false)); assertEquals(1, Search.distance("amtrix", "matrix", 1, false))
        assertEquals(1, Search.distance("wladza", "wladca", 1, false)); assertEquals(2, Search.distance("abcdefgh", "xbcdefgy", 2, false))
        assertEquals(3, Search.distance("abcdefgh", "xycdefgz", 2, false))
        assertEquals(1, Search.distance("piersi", "pierscieni", 1, true)); assertEquals(0, Search.distance("gwiez", "gwiezdne", 1, true))
        assertEquals(listOf(0, 1, 1, 2), listOf(3, 4, 7, 8).map(Search::allowed))
        val d = Dictionary(listOf("diona", "gwiezdne", "kot", "matrix", "wojny", "蜘蛛"))
        assertEquals(listOf("matrix"), d.similar("matrxi", true)); assertEquals(listOf("gwiezdne"), d.similar("gwiazdne", true))
        assertEquals(emptyList<String>(), d.similar("kod", true)); assertEquals(listOf("gwiezdne"), d.similar("gwiaz", true))
    }

    @Test fun otherTitles() {
        assertEquals(listOf("Diuna / Dune", "Diuna", "Dune"), Search.titles("Diuna / Dune"))
        assertEquals(listOf("Ojciec chrzestny (The Godfather)", "Ojciec chrzestny", "The Godfather"), Search.titles("Ojciec chrzestny (The Godfather)", listOf("")))
        assertEquals(listOf("Dune"), Search.titles("Dune", listOf("DUNE", "dune")))
    }

    /** 150 thousand titles: the dictionary and scoring alone must fit far below 150 ms on a computer. */
    @Test fun speed() {
        val r = java.util.Random(7)
        fun word() = String(CharArray(3 + r.nextInt(8)) { 'a' + r.nextInt(26) })
        val vocabulary = List(60_000) { word() }.toSortedSet().toList()
        val d = Dictionary(vocabulary)
        val q = vocabulary.filter { it.length >= 8 && it[3] != it[4] }.take(20).map { it.substring(0, 3) + it[4] + it[3] + it.substring(5) }
        q.forEach { d.similar(it, true) }
        val t = System.nanoTime()
        q.forEach { assertTrue(d.similar(it, true).isNotEmpty()) }
        val ms = (System.nanoTime() - t) / 1e6 / q.size
        println("Słownik ${d.size} słów: $ms ms na słowo")
        assertTrue("$ms ms", ms < 60)
    }
}
