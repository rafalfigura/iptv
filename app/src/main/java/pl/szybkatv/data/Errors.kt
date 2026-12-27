package pl.szybkatv.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log
import org.json.JSONException
import pl.szybkatv.App
import pl.szybkatv.R
import pl.szybkatv.core.Blame
import pl.szybkatv.core.Scrub
import pl.szybkatv.core.Verdict
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import pl.szybkatv.tr

/**
 * What went wrong lately, for technically minded viewers. It has its own small database and its own thread, so it never delays anything.
 * Everything goes through [Scrub] before it is stored: no addresses, logins, passwords, keys or IP numbers.
 */
class Errors(private val app: App) {
    enum class Area(private val text: Int) {
        PLAY(R.string.area_playback), EPISODES(R.string.area_episodes), LIST(R.string.area_list), GUIDE(R.string.area_guide), ACCOUNT(R.string.blame_account), VPN(R.string.surfshark), UPDATE(R.string.area_update), IMAGES(R.string.area_images), APP(R.string.area_app);

        val label get() = tr(text)
    }

    class Entry(val id: Long, val area: Area, val first: Long, val last: Long, val count: Int, val account: String, val title: String, val text: String, val detail: String, /** Every occurrence, the newest first; older versions of the app did not save them. */ val times: List<Time> = emptyList()) {
        fun whenText() = stamp(last) + if (count > 1) tr(R.string.err_since, count, stamp(first)) else ""
        /** What it concerns; may be empty. */
        fun about() = listOf(account, title).filter { it.isNotEmpty() }.joinToString("  ·  ")
        /** "serwer 11, internet 2"; empty when nobody judged it. */
        fun blamed() = Blame.count(times.mapNotNull { it.blame })
        /** Technical details with every occurrence. */
        fun more(): String {
            val told = times.filter { it.detail.isNotEmpty() || count > 1 }
            val head = if (count > 1) tr(R.string.err_each) + (if (told.size < count) tr(R.string.err_kept, told.size, count) else "") + ":\n" else ""
            val blamed = blamed().let { if (it.isEmpty()) "" else tr(R.string.blamed, it) }
            return listOf(blamed, detail, if (told.isEmpty()) "" else head + told.joinToString("\n\n") { t -> listOf(stamp(t.at) + t.blame?.let { "  ${it.label}" }.orEmpty(), t.detail).filter { it.isNotEmpty() }.joinToString("\n") }).filter { it.isNotEmpty() }.joinToString("\n\n")
        }
        fun whole() = listOf("${stamp(last)}  ${area.label}" + if (count > 1) tr(R.string.err_times, count, stamp(first)) else "", about(), text, more()).filter { it.isNotEmpty() }.joinToString("\n")
    }

    /** One occurrence: what differs between repetitions of the same error. */
    class Time(val at: Long, val blame: Blame?, val detail: String)

    private class Base(c: Context) : SQLiteOpenHelper(c, "errors.db", null, 1) {
        override fun onCreate(d: SQLiteDatabase) = d.execSQL("CREATE TABLE error(id INTEGER PRIMARY KEY AUTOINCREMENT,area TEXT,first INTEGER,last INTEGER,n INTEGER,account TEXT,title TEXT,text TEXT,detail TEXT,sign TEXT)")
        /** Beside the old table and without a new version number, so that an earlier version of the app can still open this file. */
        override fun onOpen(d: SQLiteDatabase) { d.execSQL("CREATE TABLE IF NOT EXISTS seen(id INTEGER PRIMARY KEY AUTOINCREMENT,error INTEGER,at INTEGER,blame TEXT,detail TEXT)"); d.execSQL("CREATE INDEX IF NOT EXISTS seen_error ON seen(error)") }
        override fun onUpgrade(d: SQLiteDatabase, old: Int, new: Int) = Unit
    }

    private val base = Base(app)
    private val line = Executors.newSingleThreadExecutor { r -> Thread(r, "errors").apply { priority = Thread.MIN_PRIORITY } }
    private val crash = File(app.filesDir, "awaria.txt")
    /** Only grows, so that also data typed a moment ago or an account already deleted stays hidden. */
    private val secrets = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    /** Whether the secrets are known already; before that the text of an exception is not stored at all. */
    @Volatile private var ready = false
    @Volatile var version = 0
        private set

    /** Data that is not saved yet, e.g. an account just typed. */
    fun hide(vararg text: String) { text.forEach(::remember) }

    private fun remember(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        secrets += t
        if ("://" in t) {
            val rest = t.substringAfter("://")
            val host = rest.substringBefore('/').substringBefore('?').substringAfterLast('@')
            secrets += host; secrets += host.substringBefore(':')
            if ('@' in rest.substringBefore('/')) rest.substringBefore('@').split(':').forEach { secrets += it }
            for (p in rest.substringAfter('?', "").split('&')) if (p.substringBefore('=').lowercase() !in PLAIN) p.substringAfter('=', "").let { v -> if (v.isNotEmpty()) { secrets += v; try { secrets += java.net.URLDecoder.decode(v, "UTF-8") } catch (e: IllegalArgumentException) { } } }
        }
        secrets.removeAll { it.isBlank() }
    }

    /** After a change of accounts, so that a crash also knows what to hide. */
    fun learn() = line.execute { try { scrub() } catch (e: Exception) { } }

    private fun scrub(): Scrub {
        for (s in app.db.sources()) { remember(s.url); remember(s.user); remember(s.pass) }
        remember(app.settings.guideUrl); remember(app.settings.tmdbToken)
        ready = true
        return Scrub(secrets)
    }

    /** The very first thing at start, so that also a crash of the start itself is recorded. */
    fun watch() {
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            // The process is about to end, so this is written at once and without the database.
            try { crash.writeText("${System.currentTimeMillis()}\n${e.javaClass.simpleName}\n${try { facts() } catch (x: Throwable) { FACTS + tr(R.string.unknown_low) }}\n${tr(R.string.err_thread)} ${t.name.filter { it.isLetterOrDigit() || it in " -_" }.take(40)}\n" + trace(e, if (ready) Scrub(secrets) else null)) } catch (x: Throwable) { }
            before?.uncaughtException(t, e)
        }
    }

    /** Once the database and settings are ready: takes over what the last crash left behind. */
    fun start() {
        line.execute {
            try {
                // The handler knew only the secrets from before the crash, so everything is cleaned once more.
                val s = scrub()
                val l = if (crash.exists()) crash.readLines().map(s::name) else return@execute
                crash.delete()
                if (l.size > 2) store(Area.APP, l[0].toLong(), "", "", tr(R.string.app_crashed, l[1]), (l.drop(3) + l[2]).joinToString("\n"), l.drop(1).filterNot { it.startsWith(FACTS) }.joinToString())
            } catch (e: Exception) { Log.w(TAG, "Historia błędów: ${e.javaClass.simpleName}") }
        }
    }

    /**
     * May be called from any thread; returns at once. Things interrupted on purpose are not errors.
     * [ms] is how long it took, [attempt] which attempt it was, [more] further technical lines.
     */
    fun add(area: Area, text: String, e: Throwable? = null, account: String = "", title: String = "", ms: Long = -1, attempt: Int = 0, more: String = "", code: String = "",
            /** When it happened, if not now. */ at: Long = System.currentTimeMillis(), /** Whose fault it was. */ verdict: Verdict? = null, /** Times of the steps of the connection. */ steps: String = "") {
        if (e != null && generateSequence(e) { it.cause }.take(8).any { it is Halted || it is InterruptedException }) return
        // A refusal without Surfshark matters only where somebody was waiting; the loss of Surfshark has its own entry.
        if (e is Vpn.Blocked && area != Area.PLAY && area != Area.EPISODES) return
        val facts = facts()
        try {
            line.execute {
                try {
                    val s = scrub()
                    val what = if (e == null) "" else tr(R.string.err_error, chain(e))
                    val stage = if (e == null) "" else stage(e).let { if (it.isEmpty()) "" else tr(R.string.err_stage, it) }
                    val said = if (e == null) "" else messages(e).joinToString(" | ").let { if (it.isEmpty()) "" else tr(R.string.err_text, Causes.plain(s.text(it)).take(3000)) }
                    val where = if (e == null || area != Area.APP) "" else trace(e, null)
                    val fixed = listOf(what, code, stage, said, s.name(more), where).filter { it.isNotEmpty() }
                    val changing = listOf(if (attempt > 0) tr(R.string.err_attempt, attempt) else "", if (ms >= 0) tr(R.string.err_time, ms) else "", facts)
                    store(area, at, s.name(account), s.name(title), s.text(text), (fixed + changing.filter { it.isNotEmpty() }).joinToString("\n"), listOf(what, code, stage).joinToString("|"), verdict?.blame,
                        listOf(verdict?.why.orEmpty(), changing.take(2).filter { it.isNotEmpty() }.joinToString(", "), s.name(steps)).filter { it.isNotEmpty() }.joinToString("\n"))
                } catch (x: Exception) { Log.w(TAG, "Historia błędów: ${x.javaClass.simpleName}") }
            }
        } catch (x: java.util.concurrent.RejectedExecutionException) { }
    }

    private fun facts(): String {
        val v = app.vpn
        val state = when (v.state) {
            Vpn.State.CONFIRMED -> tr(R.string.vpn_on); Vpn.State.UNCONFIRMED -> tr(R.string.vpn_unconfirmed); Vpn.State.CHECKING -> tr(R.string.connecting); Vpn.State.NOT_SURFSHARK -> tr(R.string.vpn_other)
            Vpn.State.DISCONNECTED -> tr(R.string.vpn_disconnected); Vpn.State.NOT_INSTALLED -> tr(R.string.vpn_no_app); Vpn.State.OTHER_VPN -> tr(R.string.vpn_also_other)
        }
        return "$FACTS$state" + v.place?.country?.takeIf { it.isNotEmpty() }?.let { ", $it" }.orEmpty() + tr(R.string.err_app, name())
    }

    private fun name() = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()

    /** The same thing in a row becomes one entry; pictures and account checks come many at a time, so for them an hour counts and not only the last entry. */
    private fun store(area: Area, at: Long, account: String, title: String, text: String, detail: String, sign: String, blame: Blame? = null, one: String = "") {
        val key = listOf(area.name, account, title, text, sign).joinToString("\u0001")
        val d = base.writableDatabase
        d.beginTransaction()
        try {
            val same = d.rawQuery(if (area == Area.IMAGES || area == Area.ACCOUNT) "SELECT id,sign FROM error WHERE sign=? AND last>${at - HOUR} ORDER BY id DESC LIMIT 1" else "SELECT id,sign FROM error WHERE ?<>'' ORDER BY last DESC,id DESC LIMIT 1", arrayOf(key))
                .use { c -> if (c.moveToFirst() && c.getString(1) == key) c.getLong(0) else 0L }
            val id = if (same > 0) same.also { d.execSQL("UPDATE error SET n=n+1,last=MAX(last,?),detail=? WHERE id=?", arrayOf<Any>(at, detail.take(8000), same)) }
            else d.insert("error", null, ContentValues().apply { put("area", area.name); put("first", at); put("last", at); put("n", 1); put("account", account); put("title", title); put("text", text); put("detail", detail.take(8000)); put("sign", key) })
            d.execSQL("DELETE FROM error WHERE last<${System.currentTimeMillis() - DAYS * 24 * HOUR} OR id NOT IN (SELECT id FROM error ORDER BY last DESC,id DESC LIMIT $MAX)")
            d.insert("seen", null, ContentValues().apply { put("error", id); put("at", at); put("blame", blame?.name.orEmpty()); put("detail", one) })
            d.execSQL("DELETE FROM seen WHERE error=$id AND id NOT IN (SELECT id FROM seen WHERE error=$id ORDER BY id DESC LIMIT $TIMES)")
            d.execSQL("DELETE FROM seen WHERE error NOT IN (SELECT id FROM error)")
            d.setTransactionSuccessful()
        } finally { d.endTransaction() }
        version++
    }

    /** The newest first. Call off the main thread; waits for entries already on their way. */
    fun list(area: Area? = null): List<Entry> = on {
        val times = HashMap<Long, ArrayList<Time>>()
        base.readableDatabase.rawQuery("SELECT error,at,blame,detail FROM seen ORDER BY at DESC,id DESC", null).use { c ->
            while (c.moveToNext()) times.getOrPut(c.getLong(0)) { ArrayList() } += Time(c.getLong(1), c.getString(2).takeIf { it.isNotEmpty() }?.let(Blame::of), c.getString(3))
        }
        base.readableDatabase.rawQuery("SELECT id,area,first,last,n,account,title,text,detail FROM error ORDER BY last DESC,id DESC", null).use { c ->
            val out = ArrayList<Entry>()
            while (c.moveToNext()) {
                val a = Area.entries.firstOrNull { it.name == c.getString(1) } ?: continue
                if (area == null || a == area) out += Entry(c.getLong(0), a, c.getLong(2), c.getLong(3), c.getInt(4), c.getString(5), c.getString(6), c.getString(7), Causes.plain(c.getString(8)), times[c.getLong(0)].orEmpty())
            }
            out
        }
    }

    fun clear() = on { base.writableDatabase.execSQL("DELETE FROM error"); base.writableDatabase.execSQL("DELETE FROM seen"); version++; Unit }

    /** Work for the same quiet thread, with everything that has to be hidden. */
    internal fun later(block: (Scrub) -> Unit) = try {
        line.execute { try { block(scrub()) } catch (e: Exception) { Log.w(TAG, "Historia błędów: ${e.javaClass.simpleName}") } }
    } catch (e: java.util.concurrent.RejectedExecutionException) { }

    /** Takes secrets out of a text that is about to be shown; [done] comes on the main thread. */
    fun clean(text: String, done: (String) -> Unit) = later { s -> val t = Causes.plain(text.lines().joinToString("\n") { s.text(it) }); app.ui { done(t) } }

    internal fun <T> on(block: () -> T): T { val f = FutureTask(block); line.execute(f); return f.get(8, TimeUnit.SECONDS) }

    companion object {
        private const val TAG = "SzybkaTV"
        const val MAX = 500
        const val DAYS = 14
        /** How many occurrences of one error are kept. */
        const val TIMES = 100
        const val FILE = "szybka-tv-bledy.txt"
        private const val HOUR = 3600_000L
        private const val FACTS = "Surfshark: "
        /** Parts of an address that are no secret; hiding them would only make texts unreadable. */
        private val PLAIN = setOf("type", "output", "action")

        fun stamp(at: Long): String = SimpleDateFormat(tr(R.string.date_stamp), Locale.ROOT).format(Date(at))

        fun text(all: List<Entry>) = tr(R.string.err_title, stamp(System.currentTimeMillis())) + all.joinToString("\n\n") { it.whole() } + "\n"

        /** One error in a few technical lines. */
        fun describe(e: Throwable, s: Scrub) = listOf(tr(R.string.err_error, chain(e)), stage(e).let { if (it.isEmpty()) "" else tr(R.string.err_stage, it) }, messages(e).joinToString(" | ").let { if (it.isEmpty()) "" else tr(R.string.err_text, Causes.plain(s.text(it)).take(3000)) }).filter { it.isNotEmpty() }.joinToString("\n")

        /** Kinds of errors from the outside in, with codes. */
        fun chain(e: Throwable) = Health.why(e)

        /** Our own texts repeat the short description, so only foreign ones are worth adding. */
        private fun messages(e: Throwable) = generateSequence(e) { it.cause }.take(6).filter { it !is HttpError && it !is Vpn.Blocked && it !is Net.Silent }.mapNotNull { it.message }.filter { it.isNotBlank() }.distinct().toList()

        /** Whether the device could not decode the picture or sound; [all] is the whole chain. */
        fun decoder(all: List<Throwable>) = all.any { it is androidx.media3.exoplayer.mediacodec.MediaCodecRenderer.DecoderInitializationException || it is androidx.media3.decoder.DecoderException || it is android.media.MediaCodec.CodecException }

        /** Where in the conversation with the server it broke; empty when it is not about the network. */
        fun stage(e: Throwable): String {
            val all = generateSequence(e) { it.cause }.take(8).toList()
            val last = all.last()
            return when {
                all.any { it is Vpn.Blocked } -> tr(R.string.stage_blocked)
                all.any { it is Net.Cut } -> tr(R.string.stage_read)
                all.any { it is java.net.UnknownHostException } -> "DNS"
                all.any { it is javax.net.ssl.SSLException } -> tr(R.string.stage_tls)
                all.any { it is java.net.ConnectException || it is java.net.NoRouteToHostException } || last is java.net.SocketTimeoutException && last.message.orEmpty().contains("connect", true) -> tr(R.string.connecting)
                all.any { it is HttpError || it is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException } -> tr(R.string.stage_headers)
                all.any { it is JSONException || it is org.xmlpull.v1.XmlPullParserException } -> tr(R.string.stage_parse)
                decoder(all) -> tr(R.string.stage_decoder)
                all.filterIsInstance<androidx.media3.datasource.HttpDataSource.HttpDataSourceException>().any { it.type == androidx.media3.datasource.HttpDataSource.HttpDataSourceException.TYPE_READ } -> tr(R.string.stage_read)
                last is java.net.SocketTimeoutException || last is java.net.SocketException || last is java.io.EOFException -> tr(R.string.stage_headers)
                else -> ""
            }
        }

        /** A shortened trace: classes, methods and lines, the app's own first of all. Texts only through [scrub]. */
        fun trace(e: Throwable, scrub: Scrub?): String = generateSequence(e) { it.cause }.take(4).joinToString("\n") { x ->
            val all = x.stackTrace.toList()
            val kept = (all.take(6) + all.filter { it.className.startsWith("pl.szybkatv") }.take(8)).distinct()
            x.javaClass.simpleName + (if (scrub == null || x.message == null) "" else ": " + scrub.text(x.message!!.lineSequence().first()).take(200)) +
                kept.joinToString("") { "\n  ${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
        }
    }
}
