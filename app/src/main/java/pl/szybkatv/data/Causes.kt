package pl.szybkatv.data

import androidx.annotation.OptIn
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import pl.szybkatv.core.Blame
import pl.szybkatv.core.Verdict
import pl.szybkatv.R
import pl.szybkatv.tr
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException

/** What an error says about the culprit by itself, without asking anyone. */
@OptIn(UnstableApi::class)
object Causes {
    private fun chain(e: Throwable) = generateSequence(e) { it.cause }.take(8).toList()

    /** Null when the error looks the same for a dead server and for a dead internet. */
    fun certain(e: Throwable): Verdict? {
        val all = chain(e)
        val http = all.firstNotNullOfOrNull { (it as? HttpError)?.code ?: (it as? HttpDataSource.InvalidResponseCodeException)?.responseCode }
        return when {
            all.any { it is Vpn.Blocked } -> Verdict(Blame.VPN, tr(R.string.cause_vpn))
            http != null -> when {
                Account.limitCode(http) -> Verdict(Blame.ACCOUNT, tr(R.string.cause_limit, http))
                Account.refusal(http) -> Verdict(Blame.ACCOUNT, tr(R.string.cause_refused, http))
                http == 404 -> Verdict(Blame.SERVER, tr(R.string.cause_404))
                http >= 500 -> Verdict(Blame.SERVER, tr(R.string.cause_5xx, http))
                else -> Verdict(Blame.SERVER, tr(R.string.cause_code, http))
            }
            all.any(::silent) -> Verdict(Blame.SERVER, tr(R.string.cause_empty))
            all.any { it is ConnectException && "ECONNREFUSED" in it.message.orEmpty() } -> Verdict(Blame.SERVER, tr(R.string.cause_rejected))
            all.any { it is Tunnel.Nameless } -> Verdict(Blame.SERVER, tr(R.string.cause_no_name))
            all.any { it is ParserException } -> Verdict(Blame.SERVER, tr(R.string.cause_not_video))
            Errors.decoder(all) -> Verdict(Blame.DEVICE, tr(R.string.cause_device))
            else -> null
        }
    }

    /** Whether asking about the internet makes sense. */
    fun network(e: Throwable) = chain(e).any { it is IOException }

    /** This is how OkHttp says that the connection ended before the first byte of the answer. */
    private fun silent(e: Throwable) = e is EOFException && "not found: limit=0" in e.message.orEmpty()

    private val NOTHING = Regex("""\s*(\|\s*)?(\\n|\n) not found: limit=0 content=(…|\.\.\.)""")

    /** The library ends this text with three dots, which look like something cut off, although there was nothing more. */
    fun plain(text: String) = NOTHING.replace(text) { tr(R.string.sent_nothing) }
}
