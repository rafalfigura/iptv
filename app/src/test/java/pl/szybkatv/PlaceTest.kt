package pl.szybkatv

import org.junit.Assert.*
import org.junit.Test
import pl.szybkatv.core.Hash
import pl.szybkatv.core.LongIndex
import pl.szybkatv.core.Place
import java.util.Random

/** Numbers that keep the provider's order without numbering everything anew. */
class PlaceTest {
    private fun ids(vararg old: Long, low: Long = 0, high: Long = 1L shl 38) = Place.ids(old, low, high)?.toList()

    @Test fun newItemsGoBetweenNeighbours() {
        assertEquals(listOf(1000L, 1500L, 2000L), ids(1000, 0, 2000))
        assertEquals(listOf(1000L, 1256L, 1512L), ids(1000, 0, 0))
        assertEquals(listOf(9488L, 9744L, 10_000L), ids(0, 0, 10_000))
        assertEquals(listOf(5L, 6L, 7L), ids(5, 0, 7))
        assertNull(ids(5, 0, 6, low = 4, high = 7))
    }

    @Test fun tightPlacesTakeTheirNeighbours() {
        assertEquals(listOf(5L, 261L, 517L), ids(5, 0, 6)); assertEquals(listOf(256L, 512L), ids(0, 1))
        ids(100, 0, 101, 0, 301)!!.let { assertEquals(100L, it[0]); assertEquals(301L, it[4]); assertEquals(it.sorted().distinct(), it) }
        val many = LongArray(1300) { if (it in 500 until 800) 0L else (if (it < 500) it + 1L else it - 299L) * 256 }
        val out = Place.ids(many, 0, 1L shl 38)!!
        assertTrue(many.indices.count { many[it] != 0L && many[it] != out[it] } <= 2)
        for (i in 1 until out.size) assertTrue(out[i] > out[i - 1])
    }

    @Test fun onlyTheMovedOneChanges() {
        val out = ids(300, 100, 200, 400)!!
        assertEquals(listOf(100L, 200L, 400L), out.drop(1)); assertTrue(out[0] in 1..99)
    }

    @Test fun alwaysGrowsWithinLimits() {
        val r = Random(3)
        repeat(300) {
            val old = LongArray(1 + r.nextInt(60)) { if (r.nextInt(4) == 0) 0 else 0L }.also { a -> val n = (1..a.size).map { 1000L + it * 300 }.toMutableList(); for (i in a.indices) if (r.nextInt(4) > 0) a[i] = n[i]; repeat(r.nextInt(5)) { val x = r.nextInt(a.size); val y = r.nextInt(a.size); val t = a[x]; a[x] = a[y]; a[y] = t } }
            val new = Place.ids(old, 900, 30_000)!!
            assertTrue(new.first() > 900 && new.last() < 30_000)
            for (i in 1 until new.size) assertTrue(new[i] > new[i - 1])
        }
    }

    @Test fun indexFindsEverything() {
        val r = Random(1); val all = HashMap<Long, Int>(); val index = LongIndex()
        repeat(5_000) { val k = r.nextLong() shr r.nextInt(60); all[k] = it; index[k] = it }
        assertEquals(all.size, index.size); for ((k, v) in all) assertEquals(v, index[k]); assertEquals(-1, index[Long.MIN_VALUE + 7])
        val h = Hash(); assertNotEquals(h.add("ab").add("c").take(), h.add("a").add("bc").take()); assertEquals(h.add("a").add(5L).take(), h.add("a").add(5).take())
    }
}
