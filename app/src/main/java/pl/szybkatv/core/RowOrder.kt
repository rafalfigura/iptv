package pl.szybkatv.core

/** Order of the home screen rows. A row is known by a key made of the provider's name, which survives a playlist refresh. */
object RowOrder {
    const val USED = 0
    const val NAME = 1
    const val LIST = 2
    const val NEWEST = 3
    const val OWN = 4

    /** Fixed rows that initially stand at the very top. */
    val TOP = listOf("recent", "fav", "today", "watch")
    const val WATCH = "watch"

    fun key(kind: Int, raw: String) = "$kind:$raw"

    /**
     * [natural] are the rows in the order given by the setting, [own] the saved custom order or null.
     * New categories missing from the saved order go to the end; pinned ones stand right below the fixed rows.
     */
    fun order(natural: List<String>, own: List<String>?, pins: List<String>): List<String> {
        val here = natural.toSet()
        val base = if (own == null) natural.distinct() else {
            val saved = own.toSet()
            val new = natural.distinct().filter { it !in saved }
            val out = new.filter { it in TOP && it != WATCH } + own.distinct().filter { it in here } + new.filter { it !in TOP }
            // Until someone moves "To watch" manually, it stands where it would without a custom order: at the top or below favourites.
            if (WATCH !in new) out else (if (natural.first() == WATCH) 0 else out.indexOf("fav") + 1).let { out.take(it) + WATCH + out.drop(it) }
        }
        val up = pins.distinct().filter { it in here }
        if (up.isEmpty()) return base
        val rest = base - up.toSet()
        val n = rest.takeWhile { it in TOP }.size
        return rest.take(n) + up + rest.drop(n)
    }

    /** To be saved: [now] from the screen, while categories currently missing from the playlist stay behind their old neighbour. */
    fun merge(now: List<String>, old: List<String>): List<String> {
        val here = now.toSet()
        val out = now.toMutableList()
        for ((n, k) in old.withIndex()) if (k !in here && k !in out) out.add(if (n == 0) 0 else out.indexOf(old[n - 1]) + 1, k)
        return out
    }

    /** Pinned rows that still stand where a pinned row stands after moving something to the order [now]; the rest was taken out of there by the viewer. */
    fun pins(now: List<String>, old: List<String>): List<String> {
        val kept = now.dropWhile { it in TOP && it !in old }.takeWhile { it in old }
        return if (order(now, now, kept) == now) kept + old.filter { it !in now } else old.filter { it !in now }
    }

    /** The order to save without "To watch", unless this very row was moved, now or before. */
    fun own(now: List<String>, old: List<String>, moved: Boolean) = merge(if (moved || WATCH in old) now else now - WATCH, old)

    /** By how many rows one repeat of a held arrow key moves. */
    fun step(repeat: Int) = if (repeat < 5) 1 else if (repeat < 15) 2 else 5

    fun <T> mix(lists: List<List<T>>): List<T> = (0 until (lists.maxOfOrNull { it.size } ?: 0)).flatMap { n -> lists.mapNotNull { it.getOrNull(n) } }
}
