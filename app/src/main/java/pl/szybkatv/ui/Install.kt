package pl.szybkatv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import pl.szybkatv.core.Update

/** OK on "New version": the first time leads to the system permission, later installs at once. */
object Install {
    /** The viewer went to turn the permission on; installation starts by itself on return. */
    private var waiting: (() -> Unit)? = null

    fun start(a: Activity) = a.app.updater.let { allowed(a, it::install) }

    /** Choosing an earlier version; the blocked ones say why. */
    fun back(a: Activity) {
        val u = a.app.updater
        u.earlier { all ->
            if (a.isFinishing) return@earlier
            AlertDialog.Builder(a).setTitle("Do której wersji wrócić?").setItems(all.map { "Wersja ${it.version}" }.toTypedArray()) { _, n ->
                a.app.read { val why = u.blocked(all[n]); a.app.ui { if (!a.isFinishing) confirm(a, all[n], why) } }
            }.setNegativeButton("Anuluj", null).show()
        }
    }

    private fun confirm(a: Activity, to: Update.Earlier, why: String?) {
        val u = a.app.updater
        if (why != null) { AlertDialog.Builder(a).setTitle("Nie można wrócić do wersji ${to.version}").setMessage(why).setPositiveButton("OK", null).show(); return }
        AlertDialog.Builder(a).setTitle("Wrócić do wersji ${to.version}?")
            .setMessage("Aplikacja na chwilę się zamknie. Konta, filtry, ulubione i historia zostają.\n\nDo wersji ${u.current.version} nie da się potem wrócić. Następna nowsza pojawi się jako zwykła aktualizacja.")
            .setPositiveButton("Wróć do ${to.version}") { _, _ -> allowed(a) { u.goBack(to) } }.setNegativeButton("Anuluj", null).show()
    }

    private fun allowed(a: Activity, run: () -> Unit) {
        if (a.app.updater.allowed) return run()
        AlertDialog.Builder(a).setTitle("Pozwól instalować aktualizacje")
            .setMessage("System pyta o to tylko raz. Na następnym ekranie włącz zgodę dla Szybka TV i wróć tutaj.")
            .setPositiveButton("Otwórz ustawienia") { _, _ ->
                waiting = run
                val exact = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}"))
                for (i in listOf(exact, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES), Intent(Settings.ACTION_SECURITY_SETTINGS))) try { return@setPositiveButton a.startActivity(i) } catch (e: ActivityNotFoundException) { }
                waiting = null
                Toast.makeText(a, "Włącz tę zgodę w ustawieniach Androida: Nieznane źródła", Toast.LENGTH_LONG).show()
            }.setNegativeButton("Anuluj", null).show()
    }

    fun resumed(a: Activity) { waiting?.let { waiting = null; if (a.app.updater.allowed) it() } }
}
