package pl.szybkatv.core

/** Colour legibility as defined by WCAG: a contrast ratio from 1 (identical) to 21 (black and white). */
object Contrast {
    private val LINEAR = DoubleArray(256) { val c = it / 255.0; if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4) }

    fun luminance(c: Int) = 0.2126 * LINEAR[c shr 16 and 255] + 0.7152 * LINEAR[c shr 8 and 255] + 0.0722 * LINEAR[c and 255]
    private fun ratio(a: Double, b: Double) = (maxOf(a, b) + 0.05) / (minOf(a, b) + 0.05)
    fun ratio(a: Int, b: Int) = ratio(luminance(a), luminance(b))

    /**
     * What part of a logo disappears on the [bg] background. Grid cells count, not pixels: black text next to a large yellow sign
     * disappears although most pixels are visible, while dark text with a light outline is legible.
     */
    fun lost(pixels: IntArray, w: Int, h: Int, bg: Int, least: Double = 2.0): Double {
        val back = luminance(bg)
        val all = IntArray(COLS * ROWS); val seen = IntArray(COLS * ROWS)
        for (y in 0 until h) for (x in 0 until w) {
            val p = pixels[y * w + x]
            if (p ushr 24 < 128) continue
            val cell = y * ROWS / h * COLS + x * COLS / w
            all[cell]++
            if (ratio(luminance(p), back) >= least) seen[cell]++
        }
        val few = w * h / (COLS * ROWS) / 12
        val used = all.indices.filter { all[it] > few }
        return if (used.isEmpty()) 0.0 else used.count { seen[it] * 12 < all[it] }.toDouble() / used.size
    }

    /** A backing plate only when the logo is illegible without it and really shows more on it. A logo with its own background does not need one. */
    fun needsPlate(pixels: IntArray, w: Int, h: Int, bg: Int, plate: Int): Boolean {
        if (pixels.count { it ushr 24 >= 128 } >= pixels.size * 0.93) return false
        val dark = lost(pixels, w, h, bg)
        return dark >= 0.2 && lost(pixels, w, h, plate, 1.4) < dark // vivid colours on a light background are visible even with a small difference in brightness
    }

    private const val COLS = 12
    private const val ROWS = 4
}
