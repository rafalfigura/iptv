package pl.szybkatv.data

import pl.szybkatv.App
import pl.szybkatv.core.HomeLink
import pl.szybkatv.core.Judge
import java.io.IOException

/** "Check now": from the TV outwards, step by step, ending with who is to blame. */
object Checkup {
    /** Off the main thread, and only when nothing is playing, because the account may allow a single connection. */
    fun run(app: App, sources: List<Source>): String {
        val out = ArrayList<String>()
        val home = app.probe.home()
        out += "Sieć domowa: " + when (home) { HomeLink.OK -> "działa"; HomeLink.NO_INTERNET -> "połączona, ale bez internetu"; HomeLink.NONE -> "brak połączenia"; HomeLink.UNKNOWN -> "nie wiadomo" }
        out += "Surfshark: " + if (app.vpn.connected) "połączony" else "niepołączony"
        if (!app.vpn.connected) return (listOf(if (home == HomeLink.NONE || home == HomeLink.NO_INTERNET) "Problem jest w domowym internecie." else "Aplikacja czeka na Surfsharka. Bez niego z niczym się nie łączy.") + out).joinToString("\n\n")
        val pulses = (1..3).map { app.probe.now() }
        val lost = pulses.count { it.ms < 0 }
        val slow = lost == 0 && pulses.map { it.ms }.sorted()[1] > Judge.SLOW
        out += "Internet przez Surfsharka: " + pulses.joinToString(", ") { if (it.ms >= 0) "${it.ms} ms" else "bez odpowiedzi" }
        var bad = 0; var asked = 0
        for (s in sources.filter { it.xtream }) {
            asked++
            val from = System.nanoTime()
            out += "Serwer „${s.name}”: " + try {
                val a = Net.turn(s.url, 15_000) { Account.load(s) }
                "odpowiedział po ${(System.nanoTime() - from) / 1_000_000} ms" + if (a == null) "" else ", zajęte połączenia: ${a.active} z ${a.max}"
            } catch (e: Halted) { throw e } catch (e: IOException) { bad++; Causes.certain(e)?.why ?: "nie odpowiedział przez ${Judge.time((System.nanoTime() - from) / 1_000_000)} (${Errors.chain(e)})" }
            catch (e: org.json.JSONException) { bad++; "odpowiedział, ale nie danymi konta" }
        }
        val end = when {
            lost == 3 -> "Internet teraz nie działa. To nie wina serwera IPTV."
            lost > 0 || slow -> "Internet działa niestabilnie albo bardzo wolno."
            bad > 0 -> "Internet działa, problem jest po stronie serwera IPTV."
            asked == 0 -> "Internet działa. Nie ma włączonego konta, którego serwer można sprawdzić."
            else -> "Teraz wszystko odpowiada: internet i serwer IPTV."
        }
        return (listOf(end) + out).joinToString("\n\n")
    }
}
