package pl.szybkatv.core

import pl.szybkatv.R
import pl.szybkatv.tr
import java.io.ByteArrayOutputStream
import java.io.IOException

/** A DNS question for an IPv4 address and reading the answer; without networking, so that a test can check it. */
object DnsPacket {
    class Answer(val addresses: List<ByteArray>, /** In seconds. */ val ttl: Int, val truncated: Boolean, /** 0 means no error, 3 a name that does not exist. */ val code: Int)

    fun query(id: Int, host: String): ByteArray {
        val o = ByteArrayOutputStream()
        fun two(v: Int) { o.write(v shr 8); o.write(v) }
        two(id); two(0x0100); two(1); two(0); two(0); two(0)
        for (label in host.trimEnd('.').split('.')) {
            val b = label.toByteArray(Charsets.US_ASCII)
            if (b.isEmpty() || b.size > 63) throw IOException(tr(R.string.bad_server_address))
            o.write(b.size); o.write(b)
        }
        o.write(0); two(A); two(IN)
        if (o.size() > 12 + 255 + 4) throw IOException(tr(R.string.bad_server_address))
        return o.toByteArray()
    }

    /** null when this is not an answer to [question]. */
    fun answer(p: ByteArray, size: Int, question: ByteArray): Answer? {
        if (size < question.size || p[0] != question[0] || p[1] != question[1] || p[2].toInt() and 0x80 == 0) return null
        // The server repeats the question; it may change the letter case in the name.
        for (i in 12 until question.size) if (lower(p[i]) != lower(question[i])) return null
        val flags = p[2].toInt()
        val code = p[3].toInt() and 15
        val found = ArrayList<ByteArray>()
        var ttl = Int.MAX_VALUE
        var at = question.size
        fun two(i: Int): Int { if (i + 2 > size) throw IOException(tr(R.string.dns_cut)); return (p[i].toInt() and 255 shl 8) or (p[i + 1].toInt() and 255) }
        val truncated = flags and 2 != 0
        if (!truncated) repeat(two(6)) {
            at = skipName(p, size, at)
            val type = two(at)
            val length = two(at + 8)
            if (type == A && two(at + 2) == IN && length == 4) {
                if (at + 14 > size) throw IOException(tr(R.string.dns_cut))
                ttl = minOf(ttl, if (p[at + 4] < 0) 0 else (two(at + 4) shl 16) or two(at + 6))
                found += p.copyOfRange(at + 10, at + 14)
            }
            at += 10 + length
        }
        return Answer(found, if (found.isEmpty()) 0 else ttl, truncated, code)
    }

    private fun lower(b: Byte) = if (b in 65..90) b + 32 else b.toInt()

    private fun skipName(p: ByteArray, size: Int, from: Int): Int {
        var at = from
        while (at < size) {
            val n = p[at].toInt() and 255
            if (n == 0) return at + 1
            if (n >= 0xC0) return at + 2
            at += n + 1
        }
        throw IOException(tr(R.string.dns_cut))
    }

    private const val A = 1
    private const val IN = 1
}
