package pl.szybkatv

import org.junit.Assert.assertEquals
import org.junit.Test
import pl.szybkatv.core.ImageQueue

class ImageQueueTest {
    private val rank = HashMap<String, Int>()
    private val started = ArrayList<String>(); private val stopped = ArrayList<String>()
    private var time = 0L
    private fun q(slots: Int) = ImageQueue<String>(slots, { rank[it] ?: 9 }, { started += it }, { stopped += it }, { time })

    @Test fun focusedThenVisibleThenNeighbours() {
        val q = q(2); rank += listOf("dalej" to 5, "widoczny" to 1, "zaznaczony" to 0)
        listOf("dalej", "widoczny", "zaznaczony").forEach(q::want); q.pump()
        assertEquals(listOf("zaznaczony", "widoczny"), started)
        q.done("widoczny", null); q.pump(); assertEquals("dalej", started.last())
    }
    @Test fun scrollingNeverLosesARequest() {
        val q = q(1); rank["a"] = 1; q.want("a"); q.pump()
        rank["a"] = ImageQueue.NEVER; q.pump(); assertEquals(listOf("a"), stopped)
        q.done("a", 0); q.pump(); assertEquals("poza ekranem czeka", 1, started.size)
        rank["a"] = 1; q.pump(); assertEquals(listOf("a", "a"), started)
    }
    @Test fun lastTileLoadsToo() {
        val q = q(3); val all = (1..20).map { "k$it" }
        all.forEachIndexed { n, k -> rank[k] = n; q.want(k) }; q.pump()
        while (q.busy > 0) { val j = started.first { it !in stopped }; stopped += j; q.done(j, null); q.pump() }
        assertEquals(all, started); assertEquals(0, q.waiting)
    }
    @Test fun failureWaitsWithoutBlockingOthers() {
        val q = q(1); rank += listOf("zly" to 0, "dobry" to 1); q.want("zly"); q.want("dobry"); q.pump()
        q.done("zly", 500); assertEquals(500L, q.pump()); assertEquals("dobry", started.last()); q.done("dobry", null)
        q.pump(); assertEquals(2, started.size)
        time = 500; q.pump(); assertEquals("zly", started.last())
    }
    @Test fun changedTileIsForgotten() {
        val q = q(1); q.want("a"); q.pump(); q.want("b"); q.drop("a"); q.drop("b")
        assertEquals(listOf("a"), stopped); q.done("a", null); q.pump(); assertEquals(listOf("a"), started)
    }
}
