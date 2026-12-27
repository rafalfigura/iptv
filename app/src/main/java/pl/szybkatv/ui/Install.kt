package pl.szybkatv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import pl.szybkatv.core.Update
import pl.szybkatv.R
import pl.szybkatv.tr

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
            AlertDialog.Builder(a).setTitle(tr(R.string.back_which)).setItems(all.map { tr(R.string.version_n, it.version) }.toTypedArray()) { _, n ->
                a.app.read { val why = u.blocked(all[n]); a.app.ui { if (!a.isFinishing) confirm(a, all[n], why) } }
            }.setNegativeButton(tr(R.string.cancel), null).show()
        }
    }

    private fun confirm(a: Activity, to: Update.Earlier, why: String?) {
        val u = a.app.updater
        if (why != null) { AlertDialog.Builder(a).setTitle(tr(R.string.back_cannot, to.version)).setMessage(why).setPositiveButton("OK", null).show(); return }
        AlertDialog.Builder(a).setTitle(tr(R.string.back_ask, to.version))
            .setMessage(tr(R.string.back_note, u.current.version))
            .setPositiveButton(tr(R.string.back_to, to.version)) { _, _ -> allowed(a) { u.goBack(to) } }.setNegativeButton(tr(R.string.cancel), null).show()
    }

    private fun allowed(a: Activity, run: () -> Unit) {
        if (a.app.updater.allowed) return run()
        AlertDialog.Builder(a).setTitle(tr(R.string.allow_updates))
            .setMessage(tr(R.string.allow_updates_note))
            .setPositiveButton(tr(R.string.open_settings)) { _, _ ->
                waiting = run
                val exact = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${a.packageName}"))
                for (i in listOf(exact, Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES), Intent(Settings.ACTION_SECURITY_SETTINGS))) try { return@setPositiveButton a.startActivity(i) } catch (e: ActivityNotFoundException) { }
                waiting = null
                Toast.makeText(a, tr(R.string.allow_unknown), Toast.LENGTH_LONG).show()
            }.setNegativeButton(tr(R.string.cancel), null).show()
    }

    fun resumed(a: Activity) { waiting?.let { waiting = null; if (a.app.updater.allowed) it() } }
}
