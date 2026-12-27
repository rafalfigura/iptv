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
import pl.szybkatv.R
import pl.szybkatv.core.Update
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import pl.szybkatv.tr

/** New versions from GitHub releases, and the way back to earlier ones: checks and downloads through the tunnel, and installs only after the viewer's OK. */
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
    /** After a change of the language: the text waiting in Settings, without any new work. */
    fun spoken() { if (step == Step.READY) ready(version) else if (!busy) text = ""; if (!busy) backText = "" }

    /** Hands the file to the system; replaced in tests. */
    var hand: (File) -> Unit = ::session

    /** Going back to an earlier version is under way or was the last thing done, so messages belong to it and not to the update. */
    @Volatile private var returning = false
    /** Result of the last step of going back, to be shown in Settings. */
    @Volatile var backText = ""
        private set
    /** What is going on now, whichever it is. */
    val saying get() = if (returning) backText else text
    private val backDir = File(app.cacheDir, "back")

    val current by lazy { read(null) ?: Update.Apk(app.packageName, "", Long.MAX_VALUE, emptySet()) }
    val busy get() = step == Step.CHECKING || step == Step.DOWNLOADING || step == Step.INSTALLING

    private fun set(s: Step, t: String) { step = s; if (returning) backText = t else text = t; app.ui { app.onUpdate?.invoke() } }
    /** A downloaded update keeps waiting for OK, whatever happens to going back. */
    private val rest get() = if (version.isNotEmpty() && file.exists()) Step.READY else Step.IDLE

    /** After start: a file downloaded earlier waits for OK, and disappears after a successful update. */
    fun start() = app.net {
        backDir.deleteRecursively()
        if (!file.exists()) { dir.deleteRecursively(); return@net }
        val new = read(file)
        if (Update.refusal(current, new) == null) ready(new!!.version) else dir.deleteRecursively()
    }

    private fun ready(v: String) { version = v; set(Step.READY, tr(R.string.upd_ready, v)) }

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
        val wait = when { !app.vpn.connected -> tr(R.string.upd_after_vpn); app.playing -> tr(R.string.upd_after_player); else -> "" }
        wanted = wait.isNotEmpty()
        if (wanted) return set(step, wait)
        app.net { check(quiet = false) }
    }

    /** After Surfshark connects or the player closes. */
    fun wish() { if (wanted && app.vpn.connected && !app.playing) now() }

    private fun check(quiet: Boolean) {
        val had = synchronized(this) { if (busy) return; returning = false; step.also { step = Step.CHECKING } }
        fun back(t: String) = if (had == Step.READY) ready(version) else set(Step.IDLE, if (quiet) "" else t)
        set(Step.CHECKING, tr(R.string.checking))
        var asked = true
        try {
            val r = Update.release(text(Update.LATEST))
            if (r == null) back(tr(R.string.upd_no_file))
            else if (!Update.newer(r.version, current.version)) back(tr(R.string.update_newest))
            // The same version would come back after leaving it, and Android would refuse it anyway.
            else if ((Update.code(r.version) ?: 0) <= current.code) back(tr(R.string.upd_replaced, r.version, current.version))
            else if (had == Step.READY && !Update.newer(r.version, version)) ready(version)
            else fetch(r, quiet)
        } catch (e: HttpError) {
            if (e.code != 404) note(tr(R.string.upd_check_failed), e)
            back(when (e.code) { 404 -> tr(R.string.upd_none); 403, 429 -> tr(R.string.github_pause); else -> tr(R.string.github_code, e.code) })
        } catch (e: Halted) { asked = false; back(tr(R.string.halted)) } catch (e: Vpn.Blocked) { asked = false; back(tr(R.string.connect_vpn_first)) }
        catch (e: IOException) { note(tr(R.string.upd_check_failed), e); back(tr(R.string.github_failed)) }
        if (asked) app.settings.updateAt = System.currentTimeMillis()
    }

    private fun fetch(r: Update.Release, quiet: Boolean) {
        found = r
        version = ""
        var error = ""
        try {
            take(r, file)
            found = null
            Log.i("SzybkaTV", "Aktualizacja: pobrana wersja ${r.version}")
            return ready(r.version)
        } catch (e: Refused) { found = null; error = e.message!!; note(tr(R.string.upd_rejected, error)) } catch (e: Halted) { error = tr(R.string.upd_finish_later) } catch (e: Vpn.Blocked) { error = tr(R.string.upd_finish_vpn) }
        catch (e: IOException) { found = null; error = tr(R.string.download_failed); note(tr(R.string.upd_download_failed), e) }
        dir.deleteRecursively()
        Log.i("SzybkaTV", "Aktualizacja: $error")
        set(Step.IDLE, if (quiet) "" else error)
    }

    private class Refused(message: String) : IOException(message)

    private fun text(url: String) = Net.open(url, timeout = 10_000, big = true, allow = Update::trusted).use { it.readBytes() }.toString(Charsets.UTF_8)

    /** Downloads [r] and checks its source, checksum, signature and version; only a good file gets the name [to]. The directory of [to] is emptied first. */
    private fun take(r: Update.Release, to: File): Update.Apk {
        val dir = to.parentFile!!
        dir.deleteRecursively(); dir.mkdirs()
        val part = File(dir, "part")
        if (app.playing) throw Halted()
        if (r.size > Update.MAX) throw Refused(tr(R.string.file_too_big))
        if (dir.usableSpace < 3 * r.size) throw Refused(tr(R.string.no_space))
        set(Step.DOWNLOADING, tr(R.string.upd_downloading, r.version))
        val sum = Update.sum(text(r.sum), r.name) ?: throw Refused(tr(R.string.upd_no_sum))
        if (Net.open(r.url, big = true, allow = Update::trusted).use { copy(it, part, r) } != sum) throw Refused(tr(R.string.upd_wrong_sum))
        val new = read(part)
        Update.refusal(current, new)?.let { throw Refused(it) }
        if (new!!.version != r.version) throw Refused(tr(R.string.upd_wrong_version))
        if (!part.renameTo(to)) throw IOException()
        return new
    }

    /** Returns the SHA-256 of what was saved. */
    private fun copy(from: java.io.InputStream, to: File, r: Update.Release): String = to.outputStream().use { out ->
        val hash = MessageDigest.getInstance("SHA-256")
        val buf = ByteArray(1 shl 16)
        var total = 0L; var shown = 0L
        while (true) {
            val n = from.read(buf)
            if (n < 0) break
            Net.guard()
            if (total == 0L && !(buf[0] == 'P'.code.toByte() && (n < 2 || buf[1] == 'K'.code.toByte()))) throw Refused(tr(R.string.update_not_app))
            total += n
            if (total > Update.MAX) throw Refused(tr(R.string.file_too_big))
            out.write(buf, 0, n); hash.update(buf, 0, n)
            if (r.size > 0 && total - shown > 1 shl 19) { shown = total; set(Step.DOWNLOADING, tr(R.string.upd_progress, total * 100 / r.size)) }
        }
        if (r.size > 0 && total != r.size) throw IOException(tr(R.string.file_incomplete))
        hex(hash.digest())
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    // --- going back to an earlier version ---

    /** Runs one step of going back; whatever stops it is shown under "Wróć do poprzedniej wersji". */
    private fun attempt(text: String, block: () -> Unit) {
        val why = when { !app.vpn.connected -> tr(R.string.connect_vpn_first); app.playing -> tr(R.string.stop_playing_first); else -> "" }
        synchronized(this) { if (busy) return; returning = true; if (why.isEmpty()) step = Step.CHECKING }
        if (why.isNotEmpty()) return set(rest, why)
        set(Step.CHECKING, text)
        app.net {
            try { block() } catch (e: Refused) { note(tr(R.string.back_rejected, e.message)); set(rest, e.message!!) }
            catch (e: Halted) { set(rest, tr(R.string.halted)) } catch (e: Vpn.Blocked) { set(rest, tr(R.string.connect_vpn_first)) }
            catch (e: HttpError) { set(rest, when (e.code) { 404 -> tr(R.string.back_none_here); 403, 429 -> tr(R.string.github_pause); else -> tr(R.string.github_code, e.code) }) }
            catch (e: IOException) { note(tr(R.string.back_download_failed), e); set(rest, tr(R.string.download_failed)) }
            finally { backDir.deleteRecursively(); if (step == Step.CHECKING || step == Step.DOWNLOADING) set(rest, "") }
        }
    }

    /** Asks which earlier versions were published for this one; [shown] is called on the main thread and only when there are any. */
    fun earlier(shown: (List<Update.Earlier>) -> Unit) = attempt(tr(R.string.back_searching)) {
        val release = text(Update.tagged(Update.origin(current.code)))
        val list = Update.list(release)?.let { Update.earlier(release, text(it), current) }.orEmpty()
        set(rest, if (list.isEmpty()) tr(R.string.back_none) else "")
        if (list.isNotEmpty()) app.ui { shown(list) }
    }

    /** Why the viewer cannot go back to this version; null when it is possible. Reads the database, so not on the main thread. */
    fun blocked(to: Update.Earlier): String? = Update.blocked(to, app.db.readableDatabase.version)

    /** Downloads and installs an earlier version over this one, so all data stays. Call only after the viewer's OK. */
    fun goBack(to: Update.Earlier) = attempt(tr(R.string.checking)) {
        blocked(to)?.let { throw Refused(it) }
        val good = File(backDir, to.file!!.name)
        if (take(to.file, good).code != to.code) throw Refused(tr(R.string.upd_wrong_version))
        if (app.playing) throw Halted()
        set(Step.INSTALLING, tr(R.string.upd_installing))
        // The system makes its own copy of the file at once.
        try { hand(good) } catch (e: IOException) { failed(tr(R.string.no_space)) } catch (e: RuntimeException) { failed(tr(R.string.upd_not_taken)) }
    }

    // --- installation ---

    /** Whether the viewer has already allowed this app to install; the system asks once. */
    val allowed get() = Build.VERSION.SDK_INT < 26 || app.packageManager.canRequestPackageInstalls()

    /** Call only after the viewer's OK. */
    fun install() {
        if (step != Step.READY) return
        returning = false
        if (app.playing) return set(step, tr(R.string.stop_playing_first))
        set(Step.INSTALLING, tr(R.string.upd_installing))
        app.net {
            // The file may have been there for a long time, so everything is checked once more.
            val no = Update.refusal(current, read(file))
            if (no != null) { dir.deleteRecursively(); return@net set(Step.IDLE, no) }
            try { hand(file) } catch (e: IOException) { failed(tr(R.string.no_space)) } catch (e: RuntimeException) { failed(tr(R.string.upd_not_taken)) }
        }
    }

    private fun note(text: String, e: Throwable? = null) = app.errors.add(Errors.Area.UPDATE, text, e, title = found?.version?.let { tr(R.string.version_low, it) }.orEmpty())

    /** The file stays, so it can be tried again. */
    private fun failed(why: String, noted: Boolean = true) { if (noted) note(why); Log.i("SzybkaTV", "Aktualizacja: $why"); set(rest, why) }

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
                @Suppress("DEPRECATION") val ask = i.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return failed(tr(R.string.upd_no_question))
                // When the viewer closes the window without an answer, the system may report nothing, so OK must keep working.
                set(rest, tr(R.string.upd_confirm))
                try { app.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: RuntimeException) { failed(tr(R.string.upd_no_question)) }
            }
            PackageInstaller.STATUS_SUCCESS -> { if (!returning) dir.deleteRecursively(); set(Step.IDLE, tr(R.string.upd_installed)) }
            PackageInstaller.STATUS_FAILURE_ABORTED -> failed(tr(R.string.upd_cancelled), noted = false)
            PackageInstaller.STATUS_FAILURE_STORAGE -> failed(tr(R.string.no_space))
            PackageInstaller.STATUS_FAILURE_BLOCKED -> failed(tr(R.string.upd_blocked))
            else -> failed(tr(R.string.upd_failed))
        }
    }

    @Suppress("DEPRECATION")
    private fun apk(f: File?): Update.Apk? {
        val pm = app.packageManager
        fun info(flags: Int): PackageInfo? = try { if (f == null) pm.getPackageInfo(app.packageName, flags) else pm.getPackageArchiveInfo(f.path, flags) } catch (e: PackageManager.NameNotFoundException) { null }
        val signed = if (Build.VERSION.SDK_INT >= 28) info(PackageManager.GET_SIGNING_CERTIFICATES)?.signingInfo?.apkContentsSigners else null
        val p = info(PackageManager.GET_SIGNATURES) ?: return null
        val certs = (signed ?: p.signatures).orEmpty().map { s -> MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).let(::hex) }.toSet()
        return Update.Apk(p.packageName, p.versionName.orEmpty(), if (Build.VERSION.SDK_INT >= 28) p.longVersionCode else p.versionCode.toLong(), certs)
    }
}

/** The answer of the system installer; reachable only from this app and for the system. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = (context.applicationContext as App).updater.result(intent)
}
