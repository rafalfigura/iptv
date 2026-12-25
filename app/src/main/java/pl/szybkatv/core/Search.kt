package pl.szybkatv.core

/** Search rules: index form, variants of query words and scoring of hits. No Android, so it can be tested. */
object Search {
    private val ROMAN = hashMapOf(
        "i" to "1", "ii" to "2", "iii" to "3", "iv" to "4", "v" to "5",
        "vi" to "6", "vii" to "7", "viii" to "8", "ix" to "9", "x" to "10",
    )
    /** Separates titles in the index; words glued in pairs follow [JOINED]. */
    const val TITLE = ';'
    const val JOINED = '#'

    /** Phonetic form of one word: rz/ż/z, ch/h and ó/u/o sound the same. */
    fun fold(word: String): String {
        val sb = StringBuilder(word.length)
        var i = 0
        while (i < word.length) {
            val c = word[i]
            val next = if (i + 1 < word.length) word[i + 1] else ' '
            when {
                c == 'r' && next == 'z' -> { sb.append('z'); i++ }
                c == 'c' && next == 'h' -> { sb.append('h'); i++ }
                c == 'u' -> sb.append('o')
                else -> sb.append(c)
            }
            i++
        }
        return sb.toString()
    }

    private fun words(norm: String) = norm.split(' ').filter { it.isNotEmpty() }

    /** A single "i" becomes 1 only at the end, because in the middle it is usually a conjunction. */
    private fun number(w: String, last: Boolean) = if (w == "i" && !last) null else ROMAN[w]

    fun foldTitle(norm: String): String {
        val w = words(norm)
        return w.indices.joinToString(" ") { number(w[it], it == w.lastIndex && it > 0) ?: fold(w[it]) }
    }

    /** Text for the index: all titles of the item and glued pairs of the first words ("spider man" and "spiderman"). */
    fun index(norms: List<String>): String {
        val titles = norms.map(::foldTitle)
        val joined = LinkedHashSet<String>()
        for (t in titles) { val w = words(t).take(4); for (i in 1 until w.size) joined += w[i - 1] + w[i] }
        return titles.joinToString(" $TITLE ") + if (joined.isEmpty()) "" else " $JOINED " + joined.joinToString(" ")
    }

    private val INNER = Regex("""[(\[]([^()\[\]]{2,})[)\]]""")

    /** The main title and all others given by the playlist, without repeats; the order matches [index]. */
    fun titles(name: String, others: List<String> = emptyList()): List<String> {
        val all = arrayListOf(name)
        val parts = name.split(" / ", " | ").map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size > 1) all += parts
        if (INNER.containsMatchIn(name)) {
            all += INNER.replace(name, " ").trim()
            INNER.findAll(name).forEach { all += it.groupValues[1].trim() }
        }
        all += others.map { it.trim() }
        val seen = HashSet<String>()
        return all.filterIndexed { i, t -> val f = foldTitle(Names.norm(t)); (f.isNotEmpty() || i == 0) && seen.add(f) }.take(8)
    }

    /** A query word in its allowed spellings. The last one may be unfinished, so it can also be the start of a word. */
    class Word(val forms: List<String>, val prefix: Boolean) {
        fun matches(w: String) = forms.any { if (prefix) w.startsWith(it) else w == it }
    }

    class Text(raw: String) {
        val norm = Names.norm(raw)
        val folded = foldTitle(norm)
        val words: List<Word>
        init {
            val w = words(norm)
            words = w.mapIndexed { i, s ->
                val last = i == w.lastIndex
                val n = number(s, last && i > 0)
                // Every word may be a beginning: "wła pier" is "Władca Pierścieni".
                if (n != null && !last) Word(listOf(n), false) else Word(listOfNotNull(fold(s), n), true)
            }
        }
        val isEmpty get() = words.isEmpty()
        /** The same query with one pair of neighbouring words glued together. */
        fun joins(): List<List<Word>> = (1 until minOf(words.size, 4)).map { i ->
            words.subList(0, i - 1) + Word(listOf(words[i - 1].forms[0] + words[i].forms[0]), true) + words.subList(i + 1, words.size)
        }
    }

    const val EQUAL = 0; const val STARTS = 1; const val ORDER = 2; const val ANY = 3; const val FUZZY = 4

    /** The lower [rank], the better; [title] is the number of the best matching title. */
    class Score(val rank: Int, val title: Int)

    fun score(q: Text, index: String): Score {
        val titles = index.substringBefore(" $JOINED ").split(" $TITLE ")
        var best = Score(FUZZY, 0)
        for ((n, t) in titles.withIndex()) {
            val r = rank(q, t)
            if (r < best.rank) best = Score(r, n)
        }
        if (best.rank == FUZZY) for ((n, t) in titles.withIndex()) {
            // "spiderman" and "spider man" are the same title.
            val a = t.replace(" ", ""); val b = q.folded.replace(" ", "")
            val r = if (a == b) EQUAL else if (a.startsWith(b)) STARTS else FUZZY
            if (r < best.rank) best = Score(r, n)
        }
        return best
    }

    private fun rank(q: Text, title: String): Int {
        if (title == q.folded) return EQUAL
        if (title.startsWith(q.folded)) return STARTS
        val w = words(title)
        var at = 0
        for (word in q.words) { while (at < w.size && !word.matches(w[at])) at++; if (at++ >= w.size) { at = -1; break } }
        if (at >= 0) return ORDER
        return if (q.words.all { x -> w.any(x::matches) }) ANY else FUZZY
    }

    /** How many typos are forgiven: short words must match exactly. */
    fun allowed(length: Int) = if (length < 4) 0 else if (length < 8) 1 else 2

    /**
     * The smallest number of typos (swapped letters too) between [q] and the word [w] or, with [prefix], its beginning.
     * Returns [max]+1 when there are more.
     */
    fun distance(q: String, w: String, max: Int, prefix: Boolean): Int {
        val n = q.length
        if (w.length < n - max || !prefix && w.length > n + max) return max + 1
        val m = minOf(w.length, n + max)
        var before = IntArray(m + 1); var prev = IntArray(m + 1) { it }; var cur = IntArray(m + 1)
        for (i in 1..n) {
            cur[0] = i
            var low = i
            for (j in 1..m) {
                var v = prev[j - 1] + if (q[i - 1] == w[j - 1]) 0 else 1
                if (prev[j] + 1 < v) v = prev[j] + 1
                if (cur[j - 1] + 1 < v) v = cur[j - 1] + 1
                if (i > 1 && j > 1 && q[i - 1] == w[j - 2] && q[i - 2] == w[j - 1] && before[j - 2] + 1 < v) v = before[j - 2] + 1
                cur[j] = v
                if (v < low) low = v
            }
            if (low > max) return max + 1
            val t = before; before = prev; prev = cur; cur = t
        }
        var best = if (w.length == m) prev[m] else max + 1
        if (prefix) for (j in maxOf(0, n - max)..m) if (prev[j] < best) best = prev[j]
        return minOf(best, max + 1)
    }
}

/** A dictionary of all words in the index, packed into one character array. */
class Dictionary(sorted: List<String>) {
    private val chars: CharArray
    private val start = IntArray(sorted.size + 1)
    private val masks = IntArray(sorted.size)
    val size get() = masks.size

    init {
        chars = CharArray(sorted.sumOf { it.length })
        var at = 0
        for ((i, w) in sorted.withIndex()) {
            start[i] = at
            w.toCharArray(chars, at); at += w.length
            masks[i] = mask(w)
        }
        start[sorted.size] = at
    }

    /** The nearest words, starting with the fewest typos. */
    fun similar(q: String, prefix: Boolean, limit: Int = 12): List<String> {
        val max = Search.allowed(q.length)
        if (max == 0) return emptyList()
        val need = mask(q)
        val found = Array(max + 1) { ArrayList<String>() }
        for (i in masks.indices) {
            val len = start[i + 1] - start[i]
            if (len < q.length - max || !prefix && len > q.length + max) continue
            // One typo can lose at most one letter of the query.
            if (Integer.bitCount(need and masks[i].inv()) > max) continue
            val w = String(chars, start[i], len)
            val d = Search.distance(q, w, max, prefix)
            if (d in 1..max && found[d].size < 200) found[d] += w
        }
        // With the same number of typos, a word of similar length is closer.
        return found.flatMap { l -> l.sortedBy { Math.abs(it.length - q.length) } }.take(limit)
    }

    private fun mask(w: String): Int {
        var m = 0
        for (c in w) m = m or (1 shl if (c in 'a'..'z') c - 'a' else 26 + (c.code and 3))
        return m
    }
}
