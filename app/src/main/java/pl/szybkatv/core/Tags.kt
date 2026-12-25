package pl.szybkatv.core

import java.text.BreakIterator
import java.util.Locale

/** A short account mark on tiles, shown when there are several accounts. */
object Tags {
    const val MAX = 5

    /** Letters as people see them: an accent or an emoji made of several codes counts once. */
    private fun letters(s: String): List<String> {
        val b = BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(s) }
        val out = ArrayList<String>()
        var from = b.first()
        while (true) { val to = b.next(); if (to == BreakIterator.DONE) return out; out += s.substring(from, to); from = to }
    }
    fun length(s: String) = letters(s).size
    private fun cut(s: String, n: Int) = letters(s).take(n).joinToString("")

    /** What the user typed: without spaces around and not longer than allowed. */
    fun clean(s: String) = cut(s.trim().replace(Regex("\\s+"), " "), MAX).trim()

    /** "Azja" gives AZJA, "Konto 1" gives KONT1: the number at the end is what tells accounts apart. */
    fun default(name: String): String {
        val s = name.uppercase(Locale.ROOT).replace(Regex("\\s+"), "")
        val number = s.takeLastWhile { it in '0'..'9' }
        return if (number.isEmpty() || number.length >= MAX) cut(s, MAX) else cut(s.dropLast(number.length), MAX - number.length) + number
    }

    /** Marks of all accounts, given as id, name and the typed mark. Defaults never repeat another mark. */
    fun of(accounts: List<Triple<Long, String, String>>): Map<Long, String> {
        val out = HashMap<Long, String>()
        for ((id, _, own) in accounts) if (own.isNotEmpty()) out[id] = own
        val taken = out.values.mapTo(HashSet()) { it.uppercase(Locale.ROOT) }
        for ((id, name, own) in accounts) if (own.isEmpty()) {
            val first = default(name).ifEmpty { "$id" }
            val tag = if (first !in taken) first else generateSequence(2) { it + 1 }.map { cut(first, MAX - "$it".length) + it }.first { it !in taken }
            taken += tag; out[id] = tag
        }
        return out
    }
}
