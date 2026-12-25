package pl.szybkatv.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

/** A random pick for today. */
object Daily {
    fun today(now: Date = Date()): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(now)

    /** Picks an item other than [current], as long as there is something to choose from. */
    fun pick(ids: LongArray, current: Long?, random: Random = Random): Long? {
        if (ids.isEmpty()) return null
        val i = random.nextInt(ids.size)
        if (ids[i] != current) return ids[i]
        return if (ids.size == 1) null else ids[(i + 1 + random.nextInt(ids.size - 1)) % ids.size]
    }
}
