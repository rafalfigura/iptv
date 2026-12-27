package pl.szybkatv.data

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.IOException
import java.text.DateFormat
import java.util.Date
import pl.szybkatv.R
import pl.szybkatv.Texts
import pl.szybkatv.tr

/** Answers the question "does IPTV work": checks the account and the server, always through the VPN. */
class Health(val ok: Boolean, val text: String, /** Only some of the playlists work. */ val partial: Boolean = false,
    /** The account itself is fine, but all its connections are in use; right after our own playback the server still counts the old stream. */ val busy: Boolean = false) {
    companion object {
        /** Only these; any other word in capitals might be a login. */
        private val ERRNO = Regex("""\b(ECONNREFUSED|ECONNRESET|ECONNABORTED|ETIMEDOUT|EHOSTUNREACH|ENETUNREACH|ENETDOWN|ENONET|EPIPE|EPERM|EACCES|EADDRNOTAVAIL|EBADF|EINVAL|EMFILE|ENOSPC|ENOENT|EPROTO|ENOTCONN|EAI_[A-Z]+)\b""")

        /** Description of an account on which nothing will play; null when the account is fine. */
        fun blockedAccount(status: String): String? = when {
            status.equals("Expired", true) -> tr(R.string.account_expired)
            status.equals("Banned", true) -> tr(R.string.account_banned)
            status.equals("Disabled", true) -> tr(R.string.account_disabled)
            else -> null
        }

        fun check(context: Context, sources: List<Source>, account: (Long, Account) -> Unit = { _, _ -> }): Health {
            if (sources.isEmpty()) return Health(false, tr(R.string.no_list))
            var bad: Health? = null
            var good: Health? = null
            for (s in sources) {
                var failure: Exception? = null
                var waits = false
                val from = android.os.SystemClock.elapsedRealtime()
                val h = try { one(context, s, account) } catch (e: Halted) { throw e } catch (e: Vpn.Blocked) { waits = true; Health(false, tr(R.string.waiting_for_vpn)) }
                catch (e: IOException) { Log.i("SzybkaTV", "IPTV: " + why(e)); failure = e; Health(false, e.message?.takeIf { e is HttpError } ?: tr(R.string.server_silent)) }
                catch (e: org.json.JSONException) { Log.i("SzybkaTV", "IPTV: odpowiedź to nie dane konta"); failure = e; Health(false, tr(R.string.server_wrong)) }
                val app = context as? pl.szybkatv.App
                if (!h.ok && !waits && !(h.busy && app?.lingering == true)) app?.errors?.add(Errors.Area.ACCOUNT, h.text, failure, s.name, ms = android.os.SystemClock.elapsedRealtime() - from)
                if (h.ok) good = good ?: h
                // A real failure says more than an account in use.
                else if (bad == null || bad.busy && !h.busy) bad = Health(false, if (sources.size > 1) "${s.name}: ${h.text}" else h.text, busy = h.busy)
            }
            return if (good != null && bad != null) Health(true, bad.text, partial = true, busy = bad.busy) else bad ?: good!!
        }

        /** The reason without the server address: the kind of error, the HTTP code or the socket error. */
        fun why(e: Throwable): String = generateSequence(e) { it.cause }.take(6).joinToString(" < ") { x ->
            (if (x is Net.Silent) "IOException" else if (x is Tunnel.Nameless) "UnknownHostException" else x.javaClass.simpleName) + when (x) {
                is HttpError -> " HTTP ${x.code}"
                is java.net.UnknownHostException -> if (x is Tunnel.Nameless) tr(R.string.why_no_name) else tr(R.string.why_dns_silent)
                else -> ERRNO.find(x.message.orEmpty())?.let { " " + it.value }.orEmpty()
            }
        }

        private fun one(context: Context, s: Source, account: (Long, Account) -> Unit): Health {
            s.localFile(context)?.let { return if (it.exists()) Health(true, tr(R.string.works_cap)) else Health(false, tr(R.string.no_list_file)) }
            if (!s.xtream) { Net.open(s.url, s.userAgent, 10_000).close(); return Health(true, tr(R.string.works_cap)) }
            val u = JSONObject(Net.turn(s.url, 60_000) { Net.text(s.login.api(), s.userAgent) }).optJSONObject("user_info")
                ?: return Health(false, tr(R.string.server_wrong))
            if (u.optString("auth") != "1") return Health(false, tr(R.string.wrong_login))
            val a = Account.of(u)
            account(s.id, a)
            val status = u.optString("status")
            blockedAccount(status)?.let { return Health(false, it) }
            if (a.full) return Health(false, tr(R.string.account_busy, a.active, a.max), busy = true)
            val until = u.optString("exp_date").toLongOrNull()
                
            return Health(true, if (until == null) tr(R.string.works_cap) else tr(R.string.works_until, DateFormat.getDateInstance(DateFormat.SHORT, Texts.locale).format(Date(until * 1000))))
        }
    }
}
