package pl.szybkatv.core

/** Sixty-four bits standing for a set of values; two different sets practically never get the same number. */
class Hash {
    private var h = START
    fun add(s: String): Hash { for (c in s) step(c.code.toLong()); step(END); return this }
    fun add(n: Long): Hash { step(n); step(n ushr 32); return this }
    fun add(n: Int) = add(n.toLong())
    private fun step(v: Long) { h = (h xor v) * 0x100000001B3L; h = h xor (h ushr 29) }
    /** The result; afterwards the object starts anew. */
    fun take(): Long = mix(h).also { h = START }

    companion object {
        private const val START = -0x340d631b7bdddcdbL
        /** Longer than any character, so that "ab" and "c" differ from "a" and "bc". */
        private const val END = 0x1FFFFL
        fun mix(v: Long): Long { var x = v; x = (x xor (x ushr 33)) * -0xae502812aa7333L; x = (x xor (x ushr 33)) * -0x3b314601e57a13adL; return x xor (x ushr 33) }
    }
}

/** Numbers of places by a key, without an object for each: there are over a hundred thousand of them. */
class LongIndex(expected: Int = 16) {
    private var keys = LongArray(capacity(expected))
    /** Zero is an empty place, so the values are one higher. */
    private var values = IntArray(keys.size)
    var size = 0
        private set

    private fun capacity(n: Int): Int { var c = 16; while (c < n * 2) c = c shl 1; return c }
    private fun slot(key: Long): Int { var i = Hash.mix(key).toInt() and keys.size - 1; while (values[i] != 0 && keys[i] != key) i = i + 1 and keys.size - 1; return i }

    /** -1 when there is no such key. */
    operator fun get(key: Long): Int = values[slot(key)] - 1

    operator fun set(key: Long, value: Int) {
        if (size * 2 >= keys.size) grow()
        val i = slot(key)
        if (values[i] == 0) { keys[i] = key; size++ }
        values[i] = value + 1
    }

    private fun grow() {
        val k = keys; val v = values
        keys = LongArray(k.size * 2); values = IntArray(k.size * 2)
        for (n in k.indices) if (v[n] != 0) { val i = slot(k[n]); keys[i] = k[n]; values[i] = v[n] }
    }
}
