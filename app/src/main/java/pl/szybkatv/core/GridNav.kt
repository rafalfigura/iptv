package pl.szybkatv.core

/** Arrow keys in a grid whose groups have different numbers of columns. [columns]: 0 is a group header, otherwise the number of columns in the group of that tile. */
class GridNav(private val columns: List<Int>) {
    private val lines = ArrayList<IntRange>()
    private val line = IntArray(columns.size) { -1 }

    init {
        var n = 0
        while (n < columns.size) {
            if (columns[n] == 0) { n++; continue }
            var end = n
            while (end + 1 < columns.size && end + 1 < n + columns[n] && columns[end + 1] == columns[n]) end++
            for (k in n..end) line[k] = lines.size
            lines += n..end
            n = end + 1
        }
    }

    fun first() = lines.firstOrNull()?.first ?: -1

    /** Neighbour in the same row; -1 at the edge. */
    fun side(from: Int, step: Int): Int = (from + step).let { if (it in lines[line[from]]) it else -1 }

    /** The tile above or below with the nearest centre; -1 when there is nothing further. */
    fun vertical(from: Int, step: Int): Int {
        val to = lines.getOrNull(line[from] + step) ?: return -1
        val middle = (from - lines[line[from]].first + 0.5) / columns[from]
        return to.first + (middle * columns[to.first]).toInt().coerceAtMost(to.last - to.first)
    }
}
