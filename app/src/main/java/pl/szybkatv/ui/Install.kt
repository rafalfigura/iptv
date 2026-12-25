package pl.szybkatv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast

/** OK on "New version": the first time leads to the system permission, later installs at once. */
object Install {
    /** The viewer went to turn the permission on; installation starts by itself on return. */
    private var waiting = false

    fun start(a: Activity) {
        if (a.app.updater.allowed) return a.app.updater.install()
        AlertDialog.Builder(a).setTitle("Pozwól instalować aktualizacje")
            .setMessage("System pyta o to tylko raz. Na następnym ekranie włącz zgodę dla Szybka TV i wróć tutaj.")
            .setPositiveButton("Otwórz ustawienia") { _, _ ->
                waiting = true
                val exact = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}"))
                for (i in listOf(exact, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES), Intent(Settings.ACTION_SECURITY_SETTINGS))) try { return@setPositiveButton a.startActivity(i) } catch (e: ActivityNotFoundException) { }
                waiting = false
                Toast.makeText(a, "Włącz tę zgodę w ustawieniach Androida: Nieznane źródła", Toast.LENGTH_LONG).show()
            }.setNegativeButton("Anuluj", null).show()
    }

    fun resumed(a: Activity) { if (waiting) { waiting = false; if (a.app.updater.allowed) a.app.updater.install() } }
}
