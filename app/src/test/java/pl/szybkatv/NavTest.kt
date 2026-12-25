package pl.szybkatv

import org.junit.Assert.assertEquals
import org.junit.Test
import pl.szybkatv.core.Nav

class NavTest {
    @Test fun neighbourWhateverTheLength() {
        // Recently played (13), For today (3), Poland (21), a button (1)
        val rows = listOf(13, 3, 21, 1)
        assertEquals(listOf(1, 2, 3, -1), rows.indices.map { Nav.row(rows, it, 1) })
        assertEquals(listOf(-1, 0, 1, 2), rows.indices.map { Nav.row(rows, it, -1) })
    }

    @Test fun emptyAndHiddenRowsAreSkipped() {
        val rows = listOf(0, 5, 0, 0, 4, 0)
        assertEquals(1, Nav.row(rows, -1, 1)); assertEquals(4, Nav.row(rows, 1, 1)); assertEquals(1, Nav.row(rows, 4, -1))
        assertEquals(-1, Nav.row(rows, 4, 1)); assertEquals(-1, Nav.row(rows, 1, -1)); assertEquals(-1, Nav.row(emptyList(), 0, 1))
    }

    @Test fun firstVisitTakesTheNearestTile() {
        // The end of a row of 5 (width 363) lands on the last of three wide ones (605).
        assertEquals(2, Nav.tile(-1, 3, 4 * 363 + 181, 605)); assertEquals(0, Nav.tile(-1, 3, 181, 605)); assertEquals(1, Nav.tile(-1, 3, 2 * 363 + 181, 605))
        assertEquals(1, Nav.tile(-1, 2, 1700, 227)); assertEquals(0, Nav.tile(-1, 5, -40, 227)); assertEquals(0, Nav.tile(-1, 1, 900, 0))
    }

    @Test fun laterVisitsRememberTheTile() {
        assertEquals(7, Nav.tile(7, 21, 100, 227)); assertEquals(0, Nav.tile(0, 21, 1700, 227))
        assertEquals(3, Nav.tile(12, 4, 100, 227)); assertEquals(-1, Nav.tile(3, 0, 100, 227))
    }
}
