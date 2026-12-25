package pl.szybkatv.data

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.text.DateFormat
import java.util.Date

/** Answers the question "does IPTV work": checks the account and the server, always through the VPN. */
class Health(val ok: Boolean, val text: String, /** Only some of the playlists work. */ val partial: Boolean = false,
    /** The account itself is fine, but all its connections are in use; right after our own playback the server still counts the old stream. */ val busy: Boolean = false) {
    companion object {
        /** Only these; any other word in capitals might be a login. */
        private val ERRNO = Regex("""\b(ECONNREFUSED|ECONNRESET|ECONNABORTED|ETIMEDOUT|EHOSTUNREACH|ENETUNREACH|ENETDOWN|ENONET|EPIPE|EPERM|EACCES|EADDRNOTAVAIL|EBADF|EINVAL|EMFILE|ENOSPC|ENOENT|EPROTO|ENOTCONN|EAI_[A-Z]+)\b""")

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
                var failure: Exception? = null
                val from = android.os.SystemClock.elapsedRealtime()
                val h = try { one(context, s, account) } catch (e: Halted) { throw e } catch (e: Vpn.Blocked) { Health(false, "Czeka na Surfsharka") }
                catch (e: IOException) { Log.i("SzybkaTV", "IPTV: " + why(e)); failure = e; Health(false, e.message?.takeIf { it.startsWith("Serwer") } ?: "Serwer nie odpowiada") }
                catch (e: org.json.JSONException) { Log.i("SzybkaTV", "IPTV: odpowiedź to nie dane konta"); failure = e; Health(false, "Serwer odpowiada błędnie") }
                val app = context as? pl.szybkatv.App
                if (!h.ok && h.text != "Czeka na Surfsharka" && !(h.busy && app?.lingering == true)) app?.errors?.add(Errors.Area.ACCOUNT, h.text, failure, s.name, ms = android.os.SystemClock.elapsedRealtime() - from)
                if (h.ok) good = good ?: h
                // A real failure says more than an account in use.
                else if (bad == null || bad.busy && !h.busy) bad = Health(false, if (sources.size > 1) "${s.name}: ${h.text}" else h.text, busy = h.busy)
            }
            return if (good != null && bad != null) Health(true, bad.text, partial = true, busy = bad.busy) else bad ?: good!!
        }

        /** The reason without the server address: the kind of error, the HTTP code or the socket error. */
        fun why(e: Throwable): String = generateSequence(e) { it.cause }.take(6).joinToString(" < ") { x ->
            x.javaClass.simpleName + when (x) {
                is HttpError -> " HTTP ${x.code}"
                is java.net.UnknownHostException -> if (x.message == "Nie ma serwera o tej nazwie") " (nie ma takiej nazwy)" else " (DNS nie odpowiada)"
                else -> ERRNO.find(x.message.orEmpty())?.let { " " + it.value }.orEmpty()
            }
        }

        private fun one(context: Context, s: Source, account: (Long, Account) -> Unit): Health {
            s.localFile(context)?.let { return if (it.exists()) Health(true, "Działa") else Health(false, "Brak pliku listy") }
            if (!s.xtream) { Net.open(s.url, s.userAgent, 10_000).close(); return Health(true, "Działa") }
            val u = JSONObject(Net.turn(s.url, 60_000) { Net.text(s.login.api(), s.userAgent) }).optJSONObject("user_info")
                ?: return Health(false, "Serwer odpowiada błędnie")
            if (u.optString("auth") != "1") return Health(false, "Zły login lub hasło")
            val a = Account.of(u)
            account(s.id, a)
            val status = u.optString("status")
            blockedAccount(status)?.let { return Health(false, it) }
            if (a.full) return Health(false, "Konto zajęte (${a.active} z ${a.max})", busy = true)
            val until = u.optString("exp_date").toLongOrNull()
                ?.let { ", do " + DateFormat.getDateInstance(DateFormat.SHORT).format(Date(it * 1000)) }.orEmpty()
            return Health(true, "Działa$until")
        }
    }
}
