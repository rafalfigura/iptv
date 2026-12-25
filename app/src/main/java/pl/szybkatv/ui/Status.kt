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

    fun iptv(app: App): String {
        if (!app.vpn.connected) return "czeka na VPN"
        val h = app.health ?: return "sprawdzam…"
        return if (h.ok && !h.partial) "" else h.text.substringAfter(": ").lowercase()
    }

    fun openVpn(a: Activity) {
        val i = a.app.vpn.launchIntent()
        if (i != null) a.startActivity(i) else Toast.makeText(a, "Zainstaluj Surfsharka ze Sklepu Play", Toast.LENGTH_LONG).show()
    }
}
