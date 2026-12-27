package pl.szybkatv.data

import androidx.annotation.OptIn
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import pl.szybkatv.core.Blame
import pl.szybkatv.core.Verdict
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.UnknownHostException

/** What an error says about the culprit by itself, without asking anyone. */
@OptIn(UnstableApi::class)
object Causes {
    private fun chain(e: Throwable) = generateSequence(e) { it.cause }.take(8).toList()

    /** Null when the error looks the same for a dead server and for a dead internet. */
    fun certain(e: Throwable): Verdict? {
        val all = chain(e)
        val http = all.firstNotNullOfOrNull { (it as? HttpError)?.code ?: (it as? HttpDataSource.InvalidResponseCodeException)?.responseCode }
        return when {
            all.any { it is Vpn.Blocked } -> Verdict(Blame.VPN, "Surfshark był wtedy rozłączony, a bez niego aplikacja się nie łączy.")
            http != null -> when {
                Account.limitCode(http) -> Verdict(Blame.ACCOUNT, "Serwer działa, ale odmówił (kod $http): konto ma zajęte wszystkie połączenia.")
                Account.refusal(http) -> Verdict(Blame.ACCOUNT, "Serwer działa, ale odmówił dostępu (kod $http). Konto może grać gdzie indziej albo nie mieć tej pozycji.")
                http == 404 -> Verdict(Blame.SERVER, "Serwer działa, ale nie ma tej pozycji (kod 404).")
                http >= 500 -> Verdict(Blame.SERVER, "Serwer odpowiedział, że sam ma awarię (kod $http).")
                else -> Verdict(Blame.SERVER, "Serwer odpowiedział błędem (kod $http).")
            }
            all.any(::silent) -> Verdict(Blame.SERVER, "Serwer przyjął połączenie i od razu je zamknął, nie wysyłając ani jednego bajtu. Tak bywa, gdy jest przeciążony albo konto ma zajęte połączenie.")
            all.any { it is ConnectException && "ECONNREFUSED" in it.message.orEmpty() } -> Verdict(Blame.SERVER, "Serwer odrzucił połączenie.")
            all.any { it is UnknownHostException && it.message == "Nie ma serwera o tej nazwie" } -> Verdict(Blame.SERVER, "DNS działa, ale nie zna adresu tego serwera.")
            all.any { it is ParserException } -> Verdict(Blame.SERVER, "Serwer przysłał coś, czego nie da się odczytać jako film.")
            Errors.stage(e) == "dekoder" -> Verdict(Blame.DEVICE, "Telewizor albo przystawka nie poradziły sobie z tym formatem.")
            else -> null
        }
    }

    /** Whether asking about the internet makes sense. */
    fun network(e: Throwable) = chain(e).any { it is IOException }

    /** This is how OkHttp says that the connection ended before the first byte of the answer. */
    private fun silent(e: Throwable) = e is EOFException && "not found: limit=0" in e.message.orEmpty()

    private val NOTHING = Regex("""\s*(\|\s*)?(\\n|\n) not found: limit=0 content=(…|\.\.\.)""")

    /** The library ends this text with three dots, which look like something cut off, although there was nothing more. */
    fun plain(text: String) = NOTHING.replace(text) { " (serwer nie przysłał ani jednego bajtu)" }
}
