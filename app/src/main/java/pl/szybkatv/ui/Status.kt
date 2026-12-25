package pl.szybkatv.ui

import android.app.Activity
import android.widget.Toast
import pl.szybkatv.App
import pl.szybkatv.data.Vpn

/** Short descriptions of problems; an empty text means that everything works. */
object Status {
    fun vpn(app: App) = when (app.vpn.state) {
        Vpn.State.CONFIRMED -> ""
        Vpn.State.UNCONFIRMED -> "niepotwierdzony"
        Vpn.State.CHECKING -> "łączenie…"
        Vpn.State.NOT_SURFSHARK -> "to inny VPN"
        Vpn.State.DISCONNECTED -> "rozłączony"
        Vpn.State.NOT_INSTALLED -> "brak aplikacji"
        Vpn.State.OTHER_VPN -> "usuń inne VPN"
    }

    /** What to call a working connection: its country, or just Surfshark until the country is known. */
    fun place(app: App) = app.vpn.place?.country?.takeIf { it.isNotEmpty() && app.vpn.state == Vpn.State.CONFIRMED } ?: "Surfshark"

    /** Only a confirmed problem with an account; with several accounts it starts with the name of the one that fails. */
    fun iptv(app: App): String = app.trouble?.text.orEmpty().let { t ->
        val name = t.substringBefore(": ", "")
        if (name.isEmpty()) t.replaceFirstChar { it.lowercase() } else "$name, " + t.substringAfter(": ").replaceFirstChar { it.lowercase() }
    }

    fun openVpn(a: Activity) {
        val i = a.app.vpn.launchIntent()
        if (i != null) a.startActivity(i) else Toast.makeText(a, "Zainstaluj Surfsharka ze Sklepu Play", Toast.LENGTH_LONG).show()
    }
}
