package pl.szybkatv

import org.junit.Assert.assertEquals
import org.junit.Test
import pl.szybkatv.core.GridNav

class GridNavTest {
    // a header, 7 films by 5, a header, 3 channels by 4
    private val nav = GridNav(listOf(0) + List(7) { 5 } + listOf(0) + List(3) { 4 })
    @Test fun arrows() {
        assertEquals(1, nav.first())
        assertEquals(2, nav.side(1, 1)); assertEquals(-1, nav.side(5, 1)); assertEquals(-1, nav.side(1, -1)); assertEquals(-1, nav.side(6, -1))
        assertEquals(-1, nav.vertical(3, -1)); assertEquals(6, nav.vertical(1, 1)); assertEquals("krótszy wiersz", 7, nav.vertical(5, 1))
        assertEquals("przez nagłówek", 9, nav.vertical(6, 1)); assertEquals(7, nav.vertical(11, -1)); assertEquals(-1, nav.vertical(9, 1))
    }
    @Test fun oneGroupAfterAnotherWithoutLoss() {
        var n = nav.first(); val seen = arrayListOf(n)
        while (nav.vertical(n, 1).also { n = it } >= 0) seen += n
        assertEquals(listOf(1, 6, 9), seen); assertEquals(-1, GridNav(emptyList()).first())
    }
}
