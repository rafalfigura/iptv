package pl.szybkatv.data

import pl.szybkatv.App
import pl.szybkatv.core.HomeLink
import pl.szybkatv.core.Judge
import pl.szybkatv.R
import pl.szybkatv.tr
import java.io.IOException

/** "Check now": from the TV outwards, step by step, ending with who is to blame. */
object Checkup {
    /** Off the main thread, and only when nothing is playing, because the account may allow a single connection. */
    fun run(app: App, sources: List<Source>): String {
        val out = ArrayList<String>()
        val home = app.probe.home()
        out += tr(R.string.check_home) + when (home) { HomeLink.OK -> tr(R.string.works); HomeLink.NO_INTERNET -> tr(R.string.check_no_internet); HomeLink.NONE -> tr(R.string.check_none); HomeLink.UNKNOWN -> tr(R.string.blame_unknown) }
        out += "Surfshark: " + if (app.vpn.connected) tr(R.string.vpn_on) else tr(R.string.vpn_off)
        if (!app.vpn.connected) return (listOf(if (home == HomeLink.NONE || home == HomeLink.NO_INTERNET) tr(R.string.check_home_problem) else tr(R.string.check_waiting)) + out).joinToString("\n\n")
        val pulses = (1..3).map { app.probe.now() }
        val lost = pulses.count { it.ms < 0 }
        val slow = lost == 0 && pulses.map { it.ms }.sorted()[1] > Judge.SLOW
        out += tr(R.string.check_through_vpn) + pulses.joinToString(", ") { if (it.ms >= 0) "${it.ms} ms" else tr(R.string.no_answer) }
        var bad = 0; var asked = 0
        for (s in sources.filter { it.xtream }) {
            asked++
            val from = System.nanoTime()
            out += tr(R.string.check_server, s.name) + try {
                val a = Net.turn(s.url, 15_000) { Account.load(s) }
                tr(R.string.check_answered, (System.nanoTime() - from) / 1_000_000) + if (a == null) "" else tr(R.string.check_connections, a.active, a.max)
            } catch (e: Halted) { throw e } catch (e: IOException) { bad++; Causes.certain(e)?.why ?: tr(R.string.check_silent, Judge.time((System.nanoTime() - from) / 1_000_000), Errors.chain(e)) }
            catch (e: org.json.JSONException) { bad++; tr(R.string.check_wrong_answer) }
        }
        val end = when {
            lost == 3 -> tr(R.string.check_internet_down)
            lost > 0 || slow -> tr(R.string.check_internet_weak)
            bad > 0 -> tr(R.string.check_server_problem)
            asked == 0 -> tr(R.string.check_no_account)
            else -> tr(R.string.check_all_fine)
        }
        return (listOf(end) + out).joinToString("\n\n")
    }
}
