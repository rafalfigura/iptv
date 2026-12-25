package pl.szybkatv.data

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.text.DateFormat
import java.util.Date

/** Answers the question "does IPTV work": checks the account and the server, always through the VPN. */
class Health(val ok: Boolean, val text: String, /** Only some of the playlists work. */ val partial: Boolean = false) {
    companion object {
        /** Description of an account on which nothing will play; null when the account is fine. */
        fun blockedAccount(status: String): String? = when {
            status.equals("Expired", true) -> "Konto wygasło"
            status.equals("Banned", true) -> "Konto zablokowane"
            status.equals("Disabled", true) -> "Konto wyłączone"
            else -> null
        }

        fun check(context: Context, sources: List<Source>, account: (Long, Account) -> Unit = { _, _ -> }): Health {
            if (sources.isEmpty()) return Health(false, "Brak listy")
            var bad: Health? = null
            var good: Health? = null
            for (s in sources) {
                val h = try { one(context, s, account) } catch (e: Halted) { throw e } catch (e: Vpn.Blocked) { Health(false, "Czeka na Surfsharka") }
                catch (e: IOException) { Log.i("SzybkaTV", "IPTV: " + why(e)); Health(false, e.message?.takeIf { it.startsWith("Serwer") } ?: "Serwer nie odpowiada") }
                catch (e: org.json.JSONException) { Health(false, "Serwer odpowiada błędnie") }
                if (h.ok) good = good ?: h
                else bad = bad ?: Health(false, if (sources.size > 1) "${s.name}: ${h.text}" else h.text)
            }
            return if (good != null && bad != null) Health(true, bad.text, partial = true) else bad ?: good!!
        }

        /** The reason without the server address: the kind of error, the HTTP code or the socket error. */
        fun why(e: Throwable): String = generateSequence(e) { it.cause }.take(6).joinToString(" < ") { x ->
            x.javaClass.simpleName + when (x) {
                is HttpError -> " HTTP ${x.code}"
                is java.net.UnknownHostException -> if (x.message == "Nie ma serwera o tej nazwie") " (nie ma takiej nazwy)" else " (DNS nie odpowiada)"
                else -> Regex("""\bE[A-Z]{4,}\b""").find(x.message.orEmpty())?.let { " " + it.value }.orEmpty()
            }
        }

        private fun one(context: Context, s: Source, account: (Long, Account) -> Unit): Health {
            s.localFile(context)?.let { return if (it.exists()) Health(true, "Działa") else Health(false, "Brak pliku listy") }
            if (!s.xtream) { Net.open(s.url, s.userAgent, 10_000).close(); return Health(true, "Działa") }
            val u = JSONObject(Net.text(s.login.api(), s.userAgent)).optJSONObject("user_info")
                ?: return Health(false, "Serwer odpowiada błędnie")
            if (u.optString("auth") != "1") return Health(false, "Zły login lub hasło")
            account(s.id, Account.of(u))
            val status = u.optString("status")
            blockedAccount(status)?.let { return Health(false, it) }
            val until = u.optString("exp_date").toLongOrNull()
                ?.let { ", do " + DateFormat.getDateInstance(DateFormat.SHORT).format(Date(it * 1000)) }.orEmpty()
            return Health(true, "Działa$until")
        }
    }
}
