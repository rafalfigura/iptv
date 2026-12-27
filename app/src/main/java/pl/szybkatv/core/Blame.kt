package pl.szybkatv.core

/** Whose fault a break in playback was. */
enum class Blame(val label: String) {
    SERVER("serwer"), INTERNET("internet"), VPN("Surfshark"), ACCOUNT("konto"), DEVICE("telewizor"), UNKNOWN("nie wiadomo");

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
        if (pulses.isEmpty()) return Verdict(Blame.UNKNOWN, "Przerwa skończyła się, zanim udało się sprawdzić internet.")
        if (pulses.any { !it.vpn }) return Verdict(Blame.VPN, "Surfshark był wtedy rozłączony.")
        val lost = pulses.filter { it.ms < 0 }
        if (lost.isNotEmpty()) return Verdict(Blame.INTERNET, when {
            lost.any { it.home == HomeLink.NONE } -> "Telewizor stracił połączenie z siecią domową."
            lost.any { it.home == HomeLink.NO_INTERNET } -> "Sieć domowa działała, ale nie miała internetu."
            else -> "Nie odpowiadał też internet, nie tylko serwer IPTV. To łącze domowe albo Surfshark."
        })
        val ms = pulses.map { it.ms }.sorted()[pulses.size / 2]
        if (ms > SLOW) return Verdict(Blame.INTERNET, "Internet odpowiadał bardzo wolno (po $ms ms), nie tylko serwer IPTV.")
        return Verdict(Blame.SERVER, if (speed != null) "Dane płynęły za wolno (${number(speed)} Mb/s), a internet odpowiadał szybko (po $ms ms). To raczej serwer, ale pewności nie ma."
            else "Serwer IPTV milczał, a internet w tym czasie działał (odpowiedź po $ms ms).")
    }

    fun number(x: Double) = String.format(java.util.Locale("pl"), "%.1f", x)

    /** "4 s", "1 min 20 s", "2 godz. 5 min". */
    fun time(ms: Long): String {
        val s = (ms + 500) / 1000
        return when {
            s < 60 -> "$s s"
            s < 3600 -> "${s / 60} min" + if (s % 60 > 0) " ${s % 60} s" else ""
            else -> "${s / 3600} godz." + if (s / 60 % 60 > 0) " ${s / 60 % 60} min" else ""
        }
    }
}
