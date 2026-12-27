package pl.szybkatv.core

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import pl.szybkatv.R
import pl.szybkatv.tr

/**
 * What the player asked the server for in the last half an hour and what came back. In memory only.
 * Written by the loading threads, read by the screen.
 */
class Traffic(private val clock: () -> Long = System::currentTimeMillis) {
    /** One request and its response. Texts may contain secrets, so they go through [Scrub] before anyone sees them. */
    class Request(val at: Long, /** E.g. "film (mkv)"; without the address. */ val what: String, /** The request, line by line. */ val asked: String) {
        /** 0 until the headers come. */
        @Volatile var code = 0
        /** From sending the request to the headers of the response, connecting included; -1 while waiting or when nothing came. */
        @Volatile var wait = -1L
        @Volatile var bytes = 0L
        /** 0 while it is still going on. */
        @Volatile var end = 0L
        /** The response, line by line. */
        @Volatile var answer = ""
        @Volatile var steps = ""
        /** The kind of failure; empty when there was none. */
        @Volatile var error = ""
        @Volatile var why = ""
        /** The app itself ended it, e.g. because of seeking. */
        @Volatile var stopped = false
        val bad get() = error.isNotEmpty() || code >= 400
    }

    /** A copy for drawing. [speed] in Mb/s, one number for every [STEP] of time, the oldest first; the last full step ends at [end]. */
    class Shot(val now: Long, val end: Long, val speed: DoubleArray, val requests: List<Request>) {
        val from get() = now - SPAN
        val empty get() = requests.isEmpty() && speed.all { it == 0.0 }
        /** The typical response time, -1 without any. */
        val typical get() = requests.filter { !it.bad && it.wait >= 0 }.map { it.wait }.sorted().let { if (it.isEmpty()) -1 else it[it.size / 2] }
        val failed get() = requests.count { it.bad }
        /** The download speed of the last full step. */
        val current get() = speed.lastOrNull() ?: 0.0
    }

    private val requests = ArrayDeque<Request>()
    private val bytes = LongArray(COUNT + 1)
    private val steps = LongArray(COUNT + 1) { -1 }

    @Synchronized fun open(what: String, asked: String): Request {
        val r = Request(clock(), what, asked)
        while (requests.size >= MAX || requests.isNotEmpty() && over(requests.first())) requests.removeFirst()
        requests += r
        return r
    }

    @Synchronized fun got(r: Request, n: Long) {
        r.bytes += n
        val step = clock() / STEP; val i = (step % bytes.size).toInt()
        if (steps[i] != step) { steps[i] = step; bytes[i] = 0 }
        bytes[i] += n
    }

    /** Only the first end counts. */
    fun close(r: Request) { if (r.end == 0L) r.end = clock() }

    private fun over(r: Request) = r.end in 1 until clock() - SPAN

    @Synchronized fun shot(): Shot {
        val now = clock(); val step = now / STEP
        // The step that is still going on would look like a sudden drop.
        val speed = DoubleArray(COUNT) { n -> val s = step - COUNT + n; val i = (s.mod(bytes.size.toLong())).toInt(); if (steps[i] == s) bytes[i] * 8.0 / 1_000 / STEP else 0.0 }
        return Shot(now, step * STEP, speed, requests.filter { !over(it) })
    }

    companion object {
        const val SPAN = 30 * 60_000L
        const val STEP = 10_000L
        const val COUNT = (SPAN / STEP).toInt()
        private const val MAX = 2_000

        /** The top of an axis: a round number not lower than [x]. */
        fun top(x: Double, least: Double): Double {
            if (x <= least) return least
            val p = 10.0.pow(floor(log10(x)))
            return listOf(1.0, 2.0, 5.0, 10.0).first { it * p >= x * 0.999 } * p
        }

        /** What a request concerned, without its address: only the extension at the end of the path. */
        fun kind(path: String): String {
            val ext = path.substringAfterLast('/').substringAfterLast('.', "").lowercase()
            return when (ext) {
                "m3u8" -> tr(R.string.part_playlist)
                "ts" -> tr(R.string.part_stream_ts)
                "mkv", "mp4", "avi", "mov", "m4v", "webm", "mpg", "wmv", "flv" -> "film ($ext)"
                "m4s", "aac", "vtt" -> "fragment ($ext)"
                else -> tr(R.string.part_stream)
            }
        }

        fun size(n: Long): String = when {
            n < 1_000 -> "$n B"
            n < 1_000_000 -> "${n / 1_000} kB"
            n < 1_000_000_000 -> "${Judge.number(n / 1e6)} MB"
            else -> "${Judge.number(n / 1e9)} GB"
        }
    }
}
