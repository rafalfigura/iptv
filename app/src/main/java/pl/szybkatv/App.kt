package pl.szybkatv

import android.app.Activity
import android.app.Application
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import org.json.JSONObject
import pl.szybkatv.core.DiskCache
import pl.szybkatv.core.Refresh
import pl.szybkatv.data.Account
import pl.szybkatv.data.Db
import pl.szybkatv.data.Errors
import pl.szybkatv.data.Finder
import pl.szybkatv.data.Guide
import pl.szybkatv.data.Halted
import pl.szybkatv.data.Health
import pl.szybkatv.data.Home
import pl.szybkatv.data.Importer
import pl.szybkatv.data.Infos
import pl.szybkatv.data.Item
import pl.szybkatv.data.Line
import pl.szybkatv.data.Meter
import pl.szybkatv.data.Monitor
import pl.szybkatv.data.Net
import pl.szybkatv.data.Probe
import pl.szybkatv.data.Query
import pl.szybkatv.data.Reminders
import pl.szybkatv.data.Settings
import pl.szybkatv.data.Source
import pl.szybkatv.data.Tmdb
import pl.szybkatv.data.Tunnel
import pl.szybkatv.data.Updater
import pl.szybkatv.data.Vpn
import pl.szybkatv.data.Wikidata
import pl.szybkatv.ui.Images
import pl.szybkatv.ui.ReminderCard
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

class App : Application() {
    lateinit var db: Db
    lateinit var settings: Settings
    lateinit var images: Images
    lateinit var vpn: Vpn
    lateinit var guide: Guide
    val reminders by lazy { Reminders(this) }
    val card by lazy { ReminderCard(this) }
    /** Player connections. */
    val meter = Meter()
    val line = Line(meter) { vpn.client }
    lateinit var finder: Finder
    /** Home screens ready to be shown; they outlive the screen itself. */
    val shelf = pl.szybkatv.data.Shelf()
    lateinit var tmdb: Tmdb
    lateinit var infos: Infos
    lateinit var wikidata: Wikidata
    /** Last known episode lists, for when an account server does not answer. */
    lateinit var episodes: DiskCache
    /** What went wrong lately. */
    val errors by lazy { Errors(this) }
    /** Whether the internet works, regardless of the account. */
    val probe by lazy { Probe(this) }
    /** Breaks in playback and whose fault they were. */
    val monitor by lazy { Monitor(this) }
    val updater by lazy { Updater(this) }

    private val main = Handler(Looper.getMainLooper())
    /** Reads for the screen. */
    private val reads = Executors.newSingleThreadExecutor()
    /** Writes: they may wait for an import to finish, so they have their own thread. */
    private val writes = Executors.newSingleThreadExecutor()
    private val network = Executors.newFixedThreadPool(3)
    /** Prepares what may be needed in a moment, such as the home screens of the other types. */
    private val aheads = Executors.newSingleThreadExecutor()
    /** Questions somebody is waiting for on the screen; pictures and descriptions must not hold them up. */
    private val urgent = Executors.newFixedThreadPool(2)
    /** Checking accounts, which may wait long for a silent server. */
    private val checks = Executors.newSingleThreadExecutor()
    /** Search has its own thread so that it does not wait for the home screen rows. */
    private val searches = Executors.newSingleThreadExecutor()
    private val imports = Executors.newSingleThreadExecutor()
    private val importing = AtomicInteger()

    var status = ""
        private set
    /** Set by the visible screen; called on the main thread. */
    var onStatus: ((text: String, finished: Boolean) -> Unit)? = null
    /** Grows with every change in the database, so that screens know they need to refresh. */
    @Volatile var dataVersion = 0
        private set

    /** Result of the last IPTV check; null while one is running. */
    var health: Health? = null
        private set
    /** A failure confirmed by a second check, for the top bar; null when accounts work, are switched off or Surfshark is the problem. */
    var trouble: Health? = null
        private set
    /** The last check failed for the first time; the next one decides. */
    private var doubted = false
    private val queued = java.util.concurrent.atomic.AtomicBoolean()
    private val recheck = Runnable { checkHealth() }
    private fun judge(h: Health?) {
        main.removeCallbacks(recheck)
        when {
            h == null || h.ok && !h.partial -> { trouble = null; doubted = false }
            // Our own stream that has just closed is not somebody else's; ask again a moment later.
            h.busy && lingering -> { trouble = null; doubted = false; main.postDelayed(recheck, RECHECK) }
            trouble != null || doubted -> trouble = h
            else -> { doubted = true; main.postDelayed(recheck, RECHECK) }
        }
    }

    /** The last server answer about each account; kept in memory only. */
    val accounts = java.util.concurrent.ConcurrentHashMap<Long, Account>()
    /** Accounts typed but not saved, by account number; 0 is a new one. */
    val unsaved = java.util.concurrent.ConcurrentHashMap<Long, pl.szybkatv.data.Unsaved>()
    /** The visible screen learns here that the state of Surfshark or IPTV has changed. */
    var onLink: (() -> Unit)? = null
    /** The visible screen learns here about a new version of the app. */
    var onUpdate: (() -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        settings = Settings(this)
        Texts.start(this, settings.language)
        errors.watch()
        vpn = Vpn(this) { ui(::linkChanged) }
        Tunnel.forbidOthers()
        Net.guard = vpn::require
        Net.client = { vpn.client }
        vpn.start()
        registerActivityLifecycleCallbacks(screens)
        restore()
        db = Db(this)
        errors.start()
        guide = Guide(this, db, settings)
        db.join = { settings.join }
        db.off = settings::off
        db.strict = settings::strict
        finder = Finder(db)
        tmdb = Tmdb(this, settings)
        infos = Infos(db, tmdb, ::write)
        wikidata = Wikidata(DiskCache(File(cacheDir, "wikidata"), { 20_000_000L }))
        episodes = DiskCache(File(cacheDir, "episodes"), { 50_000_000L })
        images = Images(this, tmdb)
        network.execute { pl.szybkatv.core.Ahead.sweep(File(cacheDir, pl.szybkatv.ui.Feed.DIR)) }
        retag()
        describe()
        updater.start()
        RefreshJob.schedule(this)
        reminders.schedule()
    }

    override fun onConfigurationChanged(c: android.content.res.Configuration) { super.onConfigurationChanged(c); speak() }

    /** Takes over the language from Settings or from the system. Screens already open are built again when they come back. */
    fun speak() {
        if (!Texts.start(this, settings.language)) return
        updater.spoken(); describe(); changed(); checkHealth()
    }

    /** Descriptions stored in another language are asked for again. */
    private fun describe() {
        val now = Texts.locale.language
        if (settings.described == now) return
        settings.described = now
        if (tmdb.enabled) write { db.writableDatabase.execSQL("UPDATE meta SET at=0") }
    }

    /** The screen in front. */
    var front: Activity? = null
        private set

    /** Counts visible screens, so that Surfshark is checked only when somebody is watching. */
    private val screens = object : ActivityLifecycleCallbacks {
        private var shown = 0
        override fun onActivityStarted(a: Activity) { if (shown++ == 0) vpn.visible = true; images.wake() }
        override fun onActivityStopped(a: Activity) { if (--shown == 0) vpn.visible = false }
        /** The language in which a screen was built. */
        private val spoken = java.util.WeakHashMap<Activity, Int>()
        override fun onActivityCreated(a: Activity, state: Bundle?) { spoken[a] = Texts.version; card.created(a) }
        override fun onActivityResumed(a: Activity) { front = a; card.resumed(a); if (spoken[a] != Texts.version) a.recreate() }
        override fun onActivityPaused(a: Activity) { if (front === a) front = null; card.paused(a) }
        override fun onActivitySaveInstanceState(a: Activity, state: Bundle) = Unit
        override fun onActivityDestroyed(a: Activity) = card.destroyed(a)
    }

    fun ui(block: () -> Unit) { main.post(block) }
    fun read(block: () -> Unit) = reads.execute(guard(block))
    fun ahead(block: () -> Unit) = aheads.execute(guard(block))
    fun search(block: () -> Unit) = searches.execute(guard(block))
    fun write(block: () -> Unit) = writes.execute(guard(block))
    fun soon(block: () -> Unit) = urgent.execute(guard(block))
    fun net(block: () -> Unit) = network.execute(guard(block))
    /** After a running refresh and never together with it. */
    fun afterImports(block: () -> Unit) = imports.execute(guard(block))

    private fun guard(block: () -> Unit) = Runnable {
        try { block() } catch (e: Exception) { Log.w("SzybkaTV", "Zadanie w tle: ${Errors.trace(e, null)}"); errors.add(Errors.Area.APP, tr(R.string.background_failed), e) }
    }

    private var link: Vpn.State? = null

    private fun linkChanged() {
        val s = vpn.state
        if (s != link) {
            link = s
            when (s) {
                Vpn.State.DISCONNECTED -> tr(R.string.vpn_dropped)
                Vpn.State.UNCONFIRMED -> tr(R.string.vpn_not_confirmed)
                Vpn.State.NOT_SURFSHARK -> tr(R.string.vpn_foreign)
                Vpn.State.OTHER_VPN -> tr(R.string.vpn_second_app)
                Vpn.State.NOT_INSTALLED -> tr(R.string.vpn_app_missing)
                else -> null
            }?.let { errors.add(Errors.Area.VPN, it) }
        }
        images.forgetFailures()
        onLink?.invoke()
        checkHealth()
        if (vpn.connected) { refreshStale(); launcherSoon(); updater.wish() }
    }

    fun checkHealth() {
        if (!vpn.connected) {
            health = if (vpn.state == Vpn.State.CHECKING) null else Health(false, tr(R.string.waiting_for_vpn))
            judge(null)
            onLink?.invoke()
            return
        }
        // The account is left alone while something is playing; the check runs after the player closes.
        if (playing) { healthWaits = true; return }
        healthWaits = false
        health = null
        onLink?.invoke()
        // One check in the queue is enough.
        if (!queued.compareAndSet(false, true)) return
        checks.execute(guard {
            queued.set(false)
            val active = db.sources().filter { !settings.paused(it.id) }
            val h = try { Health.check(this, active) { id, a -> accounts[id] = a; settings.setConnections(id, a.max) } } catch (e: Halted) { ui { healthWaits = true }; return@guard }
            ui { health = if (vpn.connected) h else Health(false, tr(R.string.waiting_for_vpn)); judge(if (vpn.connected && active.isNotEmpty()) h else null); onLink?.invoke() }
        })
    }

    /**
     * Account data uploaded from a computer over adb to the app's private directory.
     * The file disappears once it is read, so the password stays only in the app's database.
     */
    fun importAccountFile() = write {
        val file = File(getExternalFilesDir(null) ?: return@write, "account.json")
        if (!file.exists()) return@write
        val o = try { JSONObject(file.readText()) } finally { file.delete() }
        if (o.optBoolean("backup")) backup()
        val token = o.optString("tmdb").trim()
        if (token.isNotEmpty()) settings.tmdbToken = token
        if (!o.has("url") && !o.has("file")) return@write ui { changed() }
        val user = o.optString("user")
        val upload = o.optString("file")
        val url = if (upload.isEmpty()) o.getString("url") else Source.LOCAL + (adopt(upload) ?: return@write)
        val base = if (user.isEmpty()) url else pl.szybkatv.core.XtreamLogin.baseOf(url)
        if (db.sources().none { it.url == base && it.user == user }) {
            db.addSource(o.optString("name").ifEmpty { db.freeName() }, user.isNotEmpty(), base, user, o.optString("pass"), o.optString("ua"))
        }
        ui { checkHealth(); if (vpn.connected) refreshStale() }
    }

    /** A copy of the database to fetch over adb. Since Android 11 only the app and adb can see this directory, and the database holds the account password. */
    private fun backup() {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        val to = File(getExternalFilesDir(null) ?: return, "kopia.db").apply { delete() }
        // SQLite creates a file only for itself and adb could not read it, so a plain copy goes in its place.
        val made = File(cacheDir, "kopia.db").apply { delete() }
        try { db.writableDatabase.execSQL("VACUUM INTO ?", arrayOf(made.path)); made.copyTo(to, overwrite = true) } finally { made.delete() }
        Log.i("SzybkaTV", "Kopia bazy: ${to.length()} B")
    }

    /** An uploaded copy replaces the database before anyone opens it. */
    private fun restore() {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        val from = File(getExternalFilesDir(null) ?: return, "przywroc.db").takeIf { it.isFile } ?: return
        val to = getDatabasePath("tv.db").apply { parentFile?.mkdirs() }
        for (s in listOf("-wal", "-shm", "-journal")) File(to.path + s).delete()
        from.copyTo(to, overwrite = true); from.delete()
    }

    /** Moves an uploaded playlist to the private directory; returns its name. */
    private fun adopt(name: String): String? {
        val safe = Source.safeName(name) ?: return null
        val from = File(getExternalFilesDir(null) ?: return null, safe)
        val to = File(Source.dir(this).apply { mkdirs() }, safe)
        if (from.isFile) { from.copyTo(to, overwrite = true); from.delete() }
        return safe.takeIf { to.exists() }
    }

    val isImporting get() = importing.get() > 0

    private fun report(text: String, finished: Boolean = false, changed: Boolean = false) = ui {
        status = text
        if (changed) changed()
        onStatus?.invoke(text, finished)
    }

    /** Whether the player is on: nothing is downloaded then, and an overdue refresh starts after it closes. */
    @Volatile var playing = false
        private set

    private var player: Any? = null
    private var healthWaits = false
    @Volatile private var idleSince = -IDLE
    /** The player closed so recently that the server may still count its connection. */
    val lingering get() = idleSince > 0 && SystemClock.elapsedRealtime() - idleSince < LINGER
    private val resume = Runnable { if (vpn.connected && !playing) refreshStale() }
    /** Playlists whose refresh was interrupted by playback. */
    private val interrupted = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<Long, Boolean>())

    /** [by] is the player; an old one that closes after a new one has opened can no longer turn anything on. */
    fun setPlaying(by: Any, on: Boolean) {
        if (!on && player !== by) return
        player = if (on) by else null
        playing = on
        Net.halted = on
        images.playing(on)
        if (on) return
        launcherSoon()
        if (healthWaits) checkHealth()
        // Someone looking for another film should not wait for a playlist; the refresh comes back after a longer break.
        idleSince = SystemClock.elapsedRealtime()
        main.removeCallbacks(resume); main.postDelayed(resume, IDLE)
        updater.auto()
    }

    /** The account name only makes sense when there are several accounts. */
    private fun named(s: Source, text: String) = if (db.sources().size > 1) "${s.name}: $text" else text.replaceFirstChar { it.uppercase() }

    private class Stopped : IOException()
    @Volatile private var stopping = false
    /** Interrupts the running refresh of playlists; the previous ones stay. */
    fun stopRefresh() { if (isImporting) stopping = true }

    /** What was refreshed last for each account: its data and when the refresh began. */
    private val refreshed = java.util.concurrent.ConcurrentHashMap<Long, Pair<List<String>, Long>>()

    /** [asked]: when somebody decided that a refresh was needed; one that began later has already done it. */
    fun refresh(source: Source, manual: Boolean = true, asked: Long = SystemClock.elapsedRealtime()) {
        importing.incrementAndGet()
        imports.execute {
            val began = SystemClock.elapsedRealtime()
            val data = listOf(source.url, source.user, source.pass, source.userAgent)
            if (refreshed[source.id]?.let { (what, at) -> what == data && at >= asked } == true) {
                if (importing.decrementAndGet() == 0) { stopping = false; report("", finished = true); refreshGuide() }
                return@execute
            }
            val now = System.currentTimeMillis()
            val past = settings.attempts(source.id)
            var ok = false; var changed = false
            val message = try {
                if (stopping) throw Stopped()
                if (playing) throw Halted()
                changed = Importer(this, db, { old, new -> Refresh.verdict(old, new, manual, past.held, past.heldAt, now) == Refresh.Verdict.TAKE }) { if (stopping) throw Stopped(); report(named(source, it)) }.run(source)
                settings.setAttempts(source.id, null)
                refreshed[source.id] = data to began
                ok = true
                ""
            } catch (e: Stopped) {
                // The viewer does not want it now, so it does not come back by itself for a few hours.
                settings.setAttempts(source.id, Settings.Attempts(maxOf(3, past.fails), now, past.held, past.heldAt))
                named(source, tr(R.string.refresh_stopped))
            } catch (e: Halted) { interrupted += source.id; "" } catch (e: Vpn.Blocked) { interrupted += source.id; if (manual) named(source, tr(R.string.waiting_for_vpn_low)) else "" }
            // Running out of memory on a huge playlist is a failed attempt too, not the end of all refreshing.
            catch (e: Throwable) {
                Log.w("SzybkaTV", "Import: ${e.javaClass.simpleName}")
                errors.add(Errors.Area.LIST, tr(R.string.list_refresh_failed), e, source.name, ms = System.currentTimeMillis() - now, attempt = past.fails + 1)
                val held = e as? Importer.Suspicious
                // A suspicious playlist waits an hour for confirmation, not a quarter.
                val fails = if (held != null) maxOf(2, past.fails + 1) else past.fails + 1
                settings.setAttempts(source.id, Settings.Attempts(fails, now, held?.count ?: past.held, if (held != null) now else past.heldAt))
                named(source, if (e is IOException) (e.message ?: tr(R.string.connection_error)) else if (e is OutOfMemoryError) tr(R.string.list_too_big) else tr(R.string.list_unreadable))
            } finally { if (importing.decrementAndGet() == 0) stopping = false }
            if (ok) guide.expire()
            if (changed) try { db.shrunk(Home.query(settings).with(Query.ANY)).take(20).forEach { Log.w("SzybkaTV", "Mniej niż połowa: $it") } } catch (e: Exception) { }
            // Nothing new on the playlist: the screens have nothing to load again.
            report(message, finished = true, changed = changed)
            if (importing.get() == 0) refreshGuide()
            ui(::checkHealth)
        }
    }

    /** "Refresh now": all playlists and the TV guide, without waiting for the due time. */
    fun refreshAll() = read {
        val all = db.sources().filter { !settings.paused(it.id) }
        ui { if (!isImporting) { imports.execute { guide.expire() }; all.forEach { refresh(it) }; if (all.isEmpty()) refreshGuide() } }
    }

    fun changed() { retag(); errors.learn(); dataVersion++; launcherSoon() }

    /** Account marks for tiles; empty when only one account is active. Kept in memory, because tiles ask while scrolling. */
    @Volatile var tags: Map<Long, String> = emptyMap()
        private set
    fun tag(i: Item?) = i?.let { tags[it.source] }.orEmpty()
    /** Goes to the same queue as the screens' reads and before them, so that tiles bind with the new marks. */
    private fun retag() = read { tags = tagsNow() }
    /** Reads the database. */
    fun tagsNow(): Map<Long, String> = db.sources().let { all ->
        if (all.count { !settings.paused(it.id) } < 2) emptyMap() else pl.szybkatv.core.Tags.of(all.map { Triple(it.id, it.name, settings.tag(it.id)) })
    }

    /** The player removed something from "To watch" while the screen below it was already visible. */
    var onDropped: (() -> Unit)? = null
    fun dropped() { changed(); onDropped?.invoke() }

    private val launcher by lazy { if (Launcher.supported(this)) Launcher(this) else null }
    private val publish = Runnable { net { if (!playing) try { launcher?.update() } catch (e: Exception) { Log.w("SzybkaTV", "Rzędy launchera: ${e.javaClass.simpleName}"); errors.add(Errors.Area.APP, tr(R.string.launcher_rows_failed), e) } } }

    /** Several changes in a row cause one refresh of the rows on the TV home screen. */
    private fun launcherSoon() { main.removeCallbacks(publish); main.postDelayed(publish, 5_000) }

    /** The same at once, for the nightly job: "For today" changes every day. */
    fun publishNow() { if (!playing) publish.run() }

    fun refreshStale() = refreshDue(null)

    /** Refreshes whatever is due; [done] after everything. */
    fun refreshDue(done: (() -> Unit)?) = read {
        if (done == null && SystemClock.elapsedRealtime() - idleSince < IDLE) return@read
        val now = System.currentTimeMillis(); val asked = SystemClock.elapsedRealtime()
        val due = db.sources().filter { s -> !settings.paused(s.id) && (s.id in interrupted || settings.attempts(s.id).let { Refresh.due(s.updated, it.tried, it.fails, settings.listEvery, now) }) }
        ui {
            if (!isImporting && !playing) { due.forEach { interrupted -= it.id; refresh(it, manual = false, asked = asked) }; if (due.isEmpty()) refreshGuide() }
            if (done != null) imports.execute { imports.execute(done) }
        }
    }

    companion object {
        /** After a first failure; a short outage or our own connection that the server still counts should not alarm anyone. */
        const val RECHECK = 20_000L
        /** How long servers may keep counting a stream that is already closed. */
        const val LINGER = 120_000L
        /** How long after playback a playlist may start refreshing by itself. */
        const val IDLE = 3 * 60_000L
    }

    /** The TV guide refreshes every 12 hours and after every playlist load. */
    fun refreshGuide() = imports.execute {
        if (guide.isStale && vpn.connected && !playing) try { guide.refresh(); reminders.refresh(); ui { changed(); onStatus?.invoke(status, true) } }
        catch (e: Exception) { Log.w("SzybkaTV", "Program TV: ${e.javaClass.simpleName}"); errors.add(Errors.Area.GUIDE, tr(R.string.guide_refresh_failed), e) }
    }
}
