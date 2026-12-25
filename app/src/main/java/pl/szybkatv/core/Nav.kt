package pl.szybkatv.core

/** Where focus goes between rows. Pure arithmetic, no views. */
object Nav {
    /** The neighbouring row with something to select; [tiles] are the numbers of tiles (0 = empty or hidden). -1 when there is nothing further. */
    fun row(tiles: List<Int>, from: Int, step: Int): Int {
        var n = from + step
        while (n in tiles.indices) { if (tiles[n] > 0) return n; n += step }
        return -1
    }

    /**
     * Tile in the target row: the remembered one ([last]), and on the first visit (-1) the nearest one horizontally.
     * [x] is the centre of the previous tile counted from the start of the row, [width] the tile width in the target row.
     */
    fun tile(last: Int, count: Int, x: Int, width: Int): Int {
        if (count <= 0) return -1
        return (if (last >= 0) last else if (width > 0) Math.floorDiv(x, width) else 0).coerceIn(0, count - 1)
    }
}
