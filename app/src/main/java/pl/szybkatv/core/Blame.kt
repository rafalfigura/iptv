package pl.szybkatv.core

import pl.szybkatv.R
import pl.szybkatv.Texts
import pl.szybkatv.tr

/** Whose fault a break in playback was. */
enum class Blame(private val text: Int) {
    SERVER(R.string.blame_server), INTERNET(R.string.blame_internet), VPN(R.string.surfshark), ACCOUNT(R.string.blame_account), DEVICE(R.string.blame_device), UNKNOWN(R.string.blame_unknown);

    val label get() = tr(text)

    companion object {
        fun of(name: String?) = entries.firstOrNull { it.name == name } ?: UNKNOWN

        /** "serwer 11, internet 2", the most frequent first; empty for an empty list. */
        fun count(all: List<Blame>) = all.groupingBy { it }.eachCount().entries.sortedByDescending { it.value }.joinToString(", ") { "${it.key.label} ${it.value}" }
    }
}

/** The state of the ordinary network under the VPN, according to Android. */
enum class HomeLink { OK, NO_INTERNET, NONE, UNKNOWN }

/** One question to a well-known server other than the account's; [ms] is how long the answer took, -1 without an answer. */
class Pulse(val ms: Long, val vpn: Boolean = true, val home: HomeLink = HomeLink.UNKNOWN)

class Verdict(val blame: Blame, val why: String)

/** Tells the account's server from the internet: while the stream was silent, did anything else answer? */
object Judge {
    /** An answer slower than this means that the connection itself is struggling. */
    const val SLOW = 1_500L

    /**
     * [certain] is what the error says by itself; [pulses] were taken during the break.
     * [speed] in Mb/s only when data kept coming, but too slowly.
     */
    fun of(certain: Verdict?, pulses: List<Pulse>, speed: Double? = null): Verdict {
        if (certain != null) return certain
        if (pulses.isEmpty()) return Verdict(Blame.UNKNOWN, tr(R.string.judge_too_short))
        if (pulses.any { !it.vpn }) return Verdict(Blame.VPN, tr(R.string.judge_vpn))
        val lost = pulses.filter { it.ms < 0 }
        if (lost.isNotEmpty()) return Verdict(Blame.INTERNET, when {
            lost.any { it.home == HomeLink.NONE } -> tr(R.string.judge_no_home)
            lost.any { it.home == HomeLink.NO_INTERNET } -> tr(R.string.judge_home_no_internet)
            else -> tr(R.string.judge_internet)
        })
        val ms = pulses.map { it.ms }.sorted()[pulses.size / 2]
        if (ms > SLOW) return Verdict(Blame.INTERNET, tr(R.string.judge_slow_internet, ms))
        return Verdict(Blame.SERVER, if (speed != null) tr(R.string.judge_slow_server, number(speed), ms)
            else tr(R.string.judge_silent_server, ms))
    }

    fun number(x: Double) = String.format(Texts.locale, "%.1f", x)

    /** "4 s", "1 min 20 s", "2 godz. 5 min". */
    fun time(ms: Long): String {
        val s = (ms + 500) / 1000
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${s / 60} min" + if (s % 60 > 0) " ${s % 60} s" else ""
            else -> tr(R.string.hours, s / 3600) + if (s / 60 % 60 > 0) " ${s / 60 % 60} min" else ""
        }
    }
}
