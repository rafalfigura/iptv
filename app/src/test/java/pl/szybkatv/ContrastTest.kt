package pl.szybkatv

import org.junit.Assert.*
import org.junit.Test
import pl.szybkatv.core.Contrast
import pl.szybkatv.data.Tmdb
import pl.szybkatv.ui.CARD
import pl.szybkatv.ui.DIM
import pl.szybkatv.ui.TEXT


class ContrastTest {
    @Test fun textIsReadableOnTiles() { for (c in listOf(-1, TEXT, DIM)) assertTrue(Contrast.ratio(c, CARD) >= 4.5) }
    /** White text on a completely white photo under 75% black. */
    @Test fun textIsReadableOnPictures() = assertTrue(Contrast.ratio(-1, 0xFF404040.toInt()) >= 4.5)
    @Test fun knownRatios() { assertEquals(21.0, Contrast.ratio(-1, 0xFF000000.toInt()), 0.01); assertEquals(1.0, Contrast.ratio(CARD, CARD), 0.001) }

    /** A 120×40 logo: left and right halves in the given colours, every other column transparent, so that it has no background of its own. */
    private fun plate(left: Long, right: Long = left, gaps: Boolean = true) =
        Contrast.needsPlate(IntArray(4800) { val x = it % 120; if (gaps && x % 2 == 0) 0 else (if (x < 60) left else right).toInt() }, 120, 40, CARD, 0xFFD3D9E2.toInt())

    @Test fun plateOnlyForUnreadableLogos() {
        assertFalse(plate(0xFFFFFFFF)); assertFalse(plate(0xFFF0C020)); assertFalse(plate(0xFFE02020))
        assertTrue(plate(0xFF000000)); assertTrue(plate(0xFF101860)); assertTrue(plate(0xFF5E2B78))
        assertTrue(plate(0xFFF08020, 0xFF000000)) // black text next to a bright sign
        assertFalse(plate(0xFF000000, gaps = false)) // a black rectangle is its own background
    }

    @Test fun onlySurePictures() {
        assertEquals(1, Tmdb.sure(listOf(1984, 2021), 2021)); assertEquals(-1, Tmdb.sure(listOf(2020), 2021)); assertEquals(-1, Tmdb.sure(emptyList(), 0))
        assertEquals(0, Tmdb.sure(listOf(2021), 0)); assertEquals(-1, Tmdb.sure(listOf(1984, 2021), 0))
    }
}
