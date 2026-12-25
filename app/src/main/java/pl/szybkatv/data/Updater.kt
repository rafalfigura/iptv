package pl.szybkatv.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import pl.szybkatv.App
import pl.szybkatv.core.Update
import java.io.File
import java.io.IOException
import java.security.MessageDigest

/** New versions from GitHub releases: checks and downloads through the tunnel, and installs only after the viewer's OK. */
class Updater(private val app: App) {
    enum class Step { IDLE, CHECKING, DOWNLOADING, READY, INSTALLING }

    @Volatile var step = Step.IDLE
        private set
    /** Result of the last step, to be shown in Settings. */
    @Volatile var text = ""
        private set
    /** The downloaded and verified version. */
    @Volatile var version = ""
        private set
    private val dir = File(app.cacheDir, "update")
    private val file = File(dir, Update.ASSET)
    /** A release whose download was interrupted by playback. */
    @Volatile private var found: Update.Release? = null

    /** Data of the file or, without one, of the installed app. */
    var read: (File?) -> Update.Apk? = ::apk
    /** Hands the file to the system; replaced in tests. */
    var hand: (File) -> Unit = ::session

    val current by lazy { read(null) ?: Update.Apk(app.packageName, "", Long.MAX_VALUE, emptySet()) }
    val busy get() = step == Step.CHECKING || step == Step.DOWNLOADING || step == Step.INSTALLING

    private fun set(s: Step, t: String) { step = s; text = t; app.ui { app.onUpdate?.invoke() } }

    /** After start: a file downloaded earlier waits for OK, and disappears after a successful update. */
    fun start() = app.net {
        if (!file.exists()) { dir.deleteRecursively(); return@net }
        val new = read(file)
        if (Update.refusal(current, new) == null) ready(new!!.version) else dir.deleteRecursively()
    }

    private fun ready(v: String) { version = v; set(Step.READY, "Wersja $v jest gotowa do instalacji") }

    /** In the background, at most once a day and silently. */
    fun auto() {
        if (wanted) return wish()
        if (busy || !app.vpn.connected || app.playing || app.isImporting) return
        val next = found
        if (next != null) return app.afterImports { fetch(next, quiet = true) }
        if (app.settings.autoUpdate && Update.due(app.settings.updateAt, System.currentTimeMillis())) app.afterImports { check(quiet = true) }
    }

    /** The viewer asked, but something is in the way; it runs by itself as soon as it can. */
    @Volatile private var wanted = false

    /** At the viewer's request. A playlist being refreshed is no obstacle. */
    fun now() {
        if (busy) return
        val wait = when { !app.vpn.connected -> "Sprawdzę, gdy połączy się Surfshark"; app.playing -> "Sprawdzę po zamknięciu odtwarzacza"; else -> "" }
        wanted = wait.isNotEmpty()
        if (wanted) return set(step, wait)
        app.net { check(quiet = false) }
    }

    /** After Surfshark connects or the player closes. */
    fun wish() { if (wanted && app.vpn.connected && !app.playing) now() }

    private fun check(quiet: Boolean) {
        val had = synchronized(this) { if (busy) return; step.also { step = Step.CHECKING } }
        fun back(t: String) = if (had == Step.READY) ready(version) else set(Step.IDLE, if (quiet) "" else t)
        set(Step.CHECKING, "Sprawdzam…")
        var asked = true
        try {
            val r = Update.release(Net.open(Update.LATEST, timeout = 10_000, big = true, allow = Update::trusted).use { it.readBytes() }.toString(Charsets.UTF_8))
            if (r == null) back("Ostatnie wydanie nie ma pliku aplikacji")
            else if (!Update.newer(r.version, current.version)) back("Masz najnowszą wersję")
            else if (had == Step.READY && !Update.newer(r.version, version)) ready(version)
            else fetch(r, quiet)
        } catch (e: HttpError) {
            if (e.code != 404) note("Nie udało się sprawdzić aktualizacji", e)
            back(when (e.code) { 404 -> "Nie ma jeszcze żadnego wydania"; 403, 429 -> "GitHub prosi o przerwę, spróbuj później"; else -> "GitHub odpowiedział kodem ${e.code}" })
        } catch (e: Halted) { asked = false; back("Przerwane przez odtwarzanie") } catch (e: Vpn.Blocked) { asked = false; back("Najpierw połącz Surfsharka") }
        catch (e: IOException) { note("Nie udało się sprawdzić aktualizacji", e); back("Nie udało się połączyć z GitHubem") }
        if (asked) app.settings.updateAt = System.currentTimeMillis()
    }

    private fun fetch(r: Update.Release, quiet: Boolean) {
        found = r
        version = ""
        dir.deleteRecursively(); dir.mkdirs()
        val part = File(dir, "part")
        var error = ""
        try {
            if (app.playing) throw Halted()
            if (r.size > Update.MAX) throw Refused("Plik jest za duży")
            if (dir.usableSpace < 3 * r.size) throw Refused("Za mało miejsca na urządzeniu")
            set(Step.DOWNLOADING, "Pobieram wersję ${r.version}…")
            Net.open(r.url, big = true, allow = Update::trusted).use { copy(it, part, r) }
            val new = read(part)
            Update.refusal(current, new)?.let { throw Refused(it) }
            if (new!!.version != r.version) throw Refused("Plik ma inny numer wersji niż wydanie")
            if (!part.renameTo(file)) throw IOException()
            found = null
            Log.i("SzybkaTV", "Aktualizacja: pobrana wersja ${r.version}")
            return ready(r.version)
        } catch (e: Refused) { found = null; error = e.message!!; note("Nowa wersja odrzucona: $error") } catch (e: Halted) { error = "Dokończę po odtwarzaniu" } catch (e: Vpn.Blocked) { error = "Dokończę, gdy połączy się Surfshark" }
        catch (e: IOException) { found = null; error = "Pobieranie się nie udało"; note("Nie udało się pobrać nowej wersji", e) }
        dir.deleteRecursively()
        Log.i("SzybkaTV", "Aktualizacja: $error")
        set(Step.IDLE, if (quiet) "" else error)
    }

    private class Refused(message: String) : IOException(message)

    private fun copy(from: java.io.InputStream, to: File, r: Update.Release) = to.outputStream().use { out ->
        val buf = ByteArray(1 shl 16)
        var total = 0L; var shown = 0L
        while (true) {
            val n = from.read(buf)
            if (n < 0) break
            Net.guard()
            if (total == 0L && !(buf[0] == 'P'.code.toByte() && (n < 2 || buf[1] == 'K'.code.toByte()))) throw Refused("Pobrany plik nie jest aplikacją")
            total += n
            if (total > Update.MAX) throw Refused("Plik jest za duży")
            out.write(buf, 0, n)
            if (r.size > 0 && total - shown > 1 shl 19) { shown = total; set(Step.DOWNLOADING, "Pobieram: ${total * 100 / r.size}%") }
        }
        if (r.size > 0 && total != r.size) throw IOException("Plik jest niepełny")
    }

    // --- installation ---

    /** Whether the viewer has already allowed this app to install; the system asks once. */
    val allowed get() = Build.VERSION.SDK_INT < 26 || app.packageManager.canRequestPackageInstalls()

    /** Call only after the viewer's OK. */
    fun install() {
        if (step != Step.READY) return
        if (app.playing) return set(step, "Najpierw zatrzymaj odtwarzanie")
        set(Step.INSTALLING, "Instaluję… Aplikacja na chwilę się zamknie.")
        app.net {
            // The file may have been there for a long time, so everything is checked once more.
            val no = Update.refusal(current, read(file))
            if (no != null) { dir.deleteRecursively(); return@net set(Step.IDLE, no) }
            try { hand(file) } catch (e: IOException) { failed("Za mało miejsca na urządzeniu") } catch (e: RuntimeException) { failed("System nie przyjął pliku") }
        }
    }

    private fun note(text: String, e: Throwable? = null) = app.errors.add(Errors.Area.UPDATE, text, e, title = found?.version?.let { "wersja $it" }.orEmpty())

    /** The file stays, so it can be tried again. */
    private fun failed(why: String) { if (why != "Instalacja anulowana") note(why); Log.i("SzybkaTV", "Aktualizacja: $why"); set(if (file.exists()) Step.READY else Step.IDLE, why) }

    private fun session(from: File) {
        val all = app.packageManager.packageInstaller
        all.mySessions.forEach { try { all.abandonSession(it.sessionId) } catch (e: SecurityException) { } }
        val how = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(app.packageName); setSize(from.length())
            // Since Android 12 an app can update itself without a second question; the viewer has already said OK.
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = all.createSession(how)
        all.openSession(id).use { s ->
            s.openWrite("app", 0, from.length()).use { out -> from.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            // The system adds the result to this intent, so it must be mutable; the receiver is given explicitly.
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            s.commit(PendingIntent.getBroadcast(app, id, Intent(app, UpdateReceiver::class.java), flags).intentSender)
        }
    }

    fun result(i: Intent) {
        when (i.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION") val ask = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return failed("System nie pokazał pytania")
                // When the viewer closes the window without an answer, the system may report nothing, so OK must keep working.
                set(Step.READY, "Potwierdź instalację na ekranie")
                try { app.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: RuntimeException) { failed("System nie pokazał pytania") }
            }
            PackageInstaller.STATUS_SUCCESS -> { dir.deleteRecursively(); set(Step.IDLE, "Zainstalowano") }
            PackageInstaller.STATUS_FAILURE_ABORTED -> failed("Instalacja anulowana")
            PackageInstaller.STATUS_FAILURE_STORAGE -> failed("Za mało miejsca na urządzeniu")
            PackageInstaller.STATUS_FAILURE_BLOCKED -> failed("System zablokował instalację")
            else -> failed("Instalacja się nie udała")
        }
    }

    @Suppress("DEPRECATION")
    private fun apk(f: File?): Update.Apk? {
        val pm = app.packageManager
        fun info(flags: Int): PackageInfo? = try { if (f == null) pm.getPackageInfo(app.packageName, flags) else pm.getPackageArchiveInfo(f.path, flags) } catch (e: PackageManager.NameNotFoundException) { null }
        val signed = if (Build.VERSION.SDK_INT >= 28) info(PackageManager.GET_SIGNING_CERTIFICATES)?.signingInfo?.apkContentsSigners else null
        val p = info(PackageManager.GET_SIGNATURES) ?: return null
        val certs = (signed ?: p.signatures).orEmpty().map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) } }.toSet()
        return Update.Apk(p.packageName, p.versionName.orEmpty(), if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong(), certs)
    }
}

/** The answer of the system installer; reachable only from this app and for the system. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = (context.applicationContext as App).updater.result(intent)
}
