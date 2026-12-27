package pl.szybkatv.data

import android.content.ContentValues
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.HttpDataSource
import org.json.JSONArray
import org.json.JSONObject
import pl.szybkatv.App
import pl.szybkatv.core.Blame
import pl.szybkatv.core.Judge
import pl.szybkatv.core.Pulse
import pl.szybkatv.core.Traffic
import pl.szybkatv.core.Verdict
import pl.szybkatv.R
import pl.szybkatv.tr
import java.io.IOException

/**
 * Watches the data of what is playing and remembers every break: how long, whether the picture stopped, and whose fault it was.
 * The internet is asked during the break itself, because a moment later it may be working again.
 * Lives on the main thread; [Meter] does the measuring.
 */
@OptIn(UnstableApi::class)
class Monitor(private val app: App) {
    /** A saved break. */
    class Event(val at: Long, val ms: Long, val blame: Blame, val text: String, val why: String, val detail: String)
    /** A saved viewing; [start] is how long the first picture took, -1 when it never came. */
    class Play(val at: Long, val title: String, val account: String, val live: Boolean, val start: Long, val length: Long, val stood: Long, val bytes: Long, val loading: Long, val events: List<Event>) {
        /** While downloading, so pauses with a full buffer do not count. */
        val speed get() = if (loading < 1_000 || bytes == 0L) 0.0 else bytes * 8.0 / 1_000 / loading
    }

    private class Break(val from: Long, val at: Long, val started: Boolean) {
        var ms = 0L; var stood = 0L; var silent = 0L; var asked = 0L
        var certain: Verdict? = null; var speed: Double? = null
        val pulses = ArrayList<Pulse>()
        val errors = ArrayList<Throwable>()
        var phases = ""
        fun verdict() = Judge.of(certain, pulses, speed.takeIf { silent == 0L && errors.isEmpty() })
        fun text() = when {
            stood >= 500 -> tr(R.string.mon_stood, Judge.time(stood))
            !started && errors.isNotEmpty() -> tr(R.string.mon_error_before)
            !started -> tr(R.string.mon_start_waited, Judge.time(ms))
            silent > 0 -> tr(R.string.mon_silent, Judge.time(ms))
            else -> tr(R.string.mon_error_hidden)
        }
    }

    /** A break for the chart. */
    class Mark(val at: Long, val ms: Long, val blame: Blame)

    private class Session(val at: Long, val from: Long, val title: String, val account: String, val live: Boolean) {
        var start = -1L; var bytes = 0L; var loading = 0L; var stood = 0L; var length = 0L
        val breaks = ArrayList<Break>()
    }

    private val meter = app.meter
    init { meter.failed = { e -> app.ui { hidden(e) } } }

    /** Breaks of the last half an hour, also from other films. */
    private val recent = ArrayList<Break>()
    fun marks(): List<Mark> {
        val from = System.currentTimeMillis() - Traffic.SPAN
        recent.removeAll { it !== open && it.at + it.ms < from }
        return recent.map { Mark(it.at, it.ms, it.verdict().blame) }
    }

    private var session: Session? = null
    private var open: Break? = null
    private var lastTick = 0L
    private var lastBytes = 0L
    /** When data last came, or when it was last not needed. */
    private var lastData = 0L
    /** The viewer is seeking: waiting for the picture is normal then. */
    private var excused = false
    /** The last error of a connection; the player reports the final one again. */
    private var known: Throwable? = null
    /** Time and bytes from the last few seconds. */
    private val pace = ArrayDeque<LongArray>()
    private fun now() = SystemClock.elapsedRealtime()

    fun begin(title: String, account: String, live: Boolean) {
        end()
        session = Session(System.currentTimeMillis(), now(), title, account, live)
        lastTick = now(); lastData = lastTick; lastBytes = meter.bytes.get()
        excused = false; known = null; pace.clear()
    }

    fun ready() { excused = false; session?.let { if (it.start < 0) it.start = now() - it.from } }
    fun seeking() { excused = true }

    /** Every half a second. [still]: the picture should be moving but is not. */
    fun tick(still: Boolean) {
        val s = session ?: return
        val t = now(); val step = t - lastTick; lastTick = t
        val got = meter.bytes.get()
        val asking = meter.waiting; val loading = asking || got != lastBytes
        if (got != lastBytes) { s.bytes += got - lastBytes; lastBytes = got; lastData = t }
        if (!asking) lastData = t
        if (loading) s.loading += step
        if (loading) pace += longArrayOf(t, got) else pace.clear()
        while (pace.size > 1 && pace.first()[0] < t - PACE) pace.removeFirst()
        val silent = asking && t - lastData >= SILENCE
        val stuck = still && s.start >= 0 && !excused
        val b = open
        if (!silent && !stuck) { if (b != null) close(s, b); return }
        val x = b ?: start(s, if (silent) t - lastData else step)
        x.ms = t - x.from
        if (silent) x.silent = t - lastData
        if (stuck) { x.stood += step; s.stood += step }
        if (x.speed == null && pace.size > 1 && t > pace.first()[0]) x.speed = (got - pace.first()[1]) * 8.0 / 1_000 / (t - pace.first()[0])
        if (x.certain == null && (x.asked == 0L || t - x.asked >= AGAIN)) { x.asked = t; ask(s, x) }
    }

    private fun start(s: Session, ago: Long) = Break(now() - ago, System.currentTimeMillis() - ago, s.start >= 0).also { open = it; s.breaks += it; recent += it; if (recent.size > 500) recent.removeAt(0) }

    private fun close(s: Session, b: Break) {
        open = null
        // A blink that nobody noticed.
        if (b.ms < 1_000 && b.errors.isEmpty()) { s.breaks -= b; recent -= b; return }
        save(s)
    }

    private fun ask(s: Session, b: Break, done: () -> Unit = {}) = app.probe.ask { p -> b.pulses += p; done(); if (b in s.breaks) save(s) }

    /** A connection failed. It may be repeated without the viewer noticing anything. */
    private fun hidden(e: IOException) { if (session == null) return; note(e) {}; known = e }

    /** Playback stopped with an error. [done] gets the verdict, sometimes only after a few seconds. */
    fun failed(e: Throwable, done: (Verdict) -> Unit) = note(e, done)

    private fun note(e: Throwable, done: (Verdict) -> Unit) {
        val s = session
        val b = if (s == null) Break(now(), System.currentTimeMillis(), true) else open ?: start(s, 0)
        val last = known
        if (last == null || last !in b.errors || !same(e, last)) b.errors += e
        b.phases = meter.steps.text()
        val sure = Causes.certain(e)
        when {
            sure != null -> { b.certain = sure; done(sure) }
            !Causes.network(e) -> done(Verdict(Blame.UNKNOWN, tr(R.string.mon_unclear)))
            s == null -> app.probe.ask { p -> done(Judge.of(null, listOf(p))) }
            else -> ask(s, b) { done(b.verdict()) }
        }
    }

    /** Whether the player is only repeating what the connection has already reported. */
    private fun same(e: Throwable, last: Throwable) = generateSequence(e) { it.cause }.take(8).any { it === last || last is HttpError && (it as? HttpDataSource.InvalidResponseCodeException)?.responseCode == last.code }

    /** Something known without an error, e.g. that the account is in use. */
    fun say(blame: Blame, why: String) { val s = session ?: return; (open ?: start(s, 0)).certain = Verdict(blame, why); save(s) }

    fun end() {
        val s = session ?: return
        val b = open
        if (b != null && b.ms < 1_000 && b.errors.isEmpty() && b.certain == null) { s.breaks -= b; recent -= b }
        open = null
        session = null
        s.length = now() - s.from
        save(s)
    }

    // ---------- Storage ----------

    /** A separate file, so that earlier versions of the app can still open the error history. */
    private val base = object : SQLiteOpenHelper(app, "analysis.db", null, 1) {
        override fun onCreate(d: SQLiteDatabase) = d.execSQL("CREATE TABLE play(at INTEGER PRIMARY KEY,data TEXT)")
        override fun onUpgrade(d: SQLiteDatabase, old: Int, new: Int) = Unit
    }

    private class Draft(val b: Break, val v: Verdict, val text: String, val ms: Long, val errors: List<Throwable>, val pulses: List<Pulse>, val phases: String)

    private fun save(s: Session) {
        val length = if (s.length > 0) s.length else now() - s.from
        // Channels only passed while switching would push out everything else.
        if (s.breaks.isEmpty() && (s.start < 0 || length < 15_000)) return
        val all = s.breaks.map { Draft(it, it.verdict(), it.text(), it.ms, it.errors.toList(), it.pulses.toList(), it.phases) }
        val o = JSONObject().put("live", s.live).put("start", s.start).put("length", length).put("stood", s.stood).put("bytes", s.bytes).put("loading", s.loading)
        app.errors.later { scrub ->
            o.put("title", scrub.name(s.title)).put("account", scrub.name(s.account))
            o.put("events", JSONArray(all.takeLast(EVENTS).map { d ->
                val internet = if (d.pulses.isEmpty()) "" else tr(R.string.mon_internet) + d.pulses.joinToString(", ") { if (it.ms >= 0) "${it.ms} ms" else tr(R.string.no_answer) }
                JSONObject().put("at", d.b.at).put("ms", d.ms).put("blame", d.v.blame.name).put("text", d.text).put("why", d.v.why)
                    .put("detail", (listOf(internet, d.phases) + d.errors.takeLast(5).map { Errors.describe(it, scrub) }).filter { it.isNotEmpty() }.joinToString("\n"))
            }))
            val d = base.writableDatabase
            d.insertWithOnConflict("play", null, ContentValues().apply { put("at", s.at); put("data", o.toString()) }, SQLiteDatabase.CONFLICT_REPLACE)
            d.execSQL("DELETE FROM play WHERE at<${System.currentTimeMillis() - Errors.DAYS * 86_400_000L} OR at NOT IN (SELECT at FROM play ORDER BY at DESC LIMIT $MAX)")
        }
    }

    /** The newest first. Call off the main thread; waits for what is on its way. */
    fun list(): List<Play> = app.errors.on {
        base.readableDatabase.rawQuery("SELECT at,data FROM play ORDER BY at DESC", null).use { c ->
            val out = ArrayList<Play>()
            while (c.moveToNext()) try {
                val o = JSONObject(c.getString(1)); val e = o.getJSONArray("events")
                out += Play(c.getLong(0), o.getString("title"), o.getString("account"), o.getBoolean("live"), o.getLong("start"), o.getLong("length"), o.getLong("stood"), o.getLong("bytes"), o.getLong("loading"),
                    (0 until e.length()).map { e.getJSONObject(it) }.map { Event(it.getLong("at"), it.getLong("ms"), Blame.of(it.getString("blame")), it.getString("text"), it.getString("why"), it.getString("detail")) })
            } catch (x: org.json.JSONException) { Log.w("SzybkaTV", "Analiza odtwarzania: zły wpis") }
            out
        }
    }

    fun clear(): Unit = app.errors.on { base.writableDatabase.execSQL("DELETE FROM play") }

    companion object {
        /** No data for this long, although the player asks for it, is a break. */
        const val SILENCE = 3_000L
        private const val AGAIN = 10_000L
        private const val PACE = 10_000L
        const val MAX = 100
        private const val EVENTS = 200

        /** The viewing in one line. */
        fun line(p: Play): String {
            val stops = p.events.size
            return listOf(
                if (p.start < 0) tr(R.string.mon_not_started) else tr(R.string.mon_length, Judge.time(p.length), Judge.number(p.start / 1000.0)),
                if (stops == 0) tr(R.string.mon_no_breaks) else tr(R.string.mon_breaks, Blame.count(p.events.map { it.blame })),
                if (p.stood >= 500) tr(R.string.mon_stood_low, Judge.time(p.stood)) else "",
            ).filter { it.isNotEmpty() }.joinToString("  ·  ")
        }

        /** Everything about one viewing. */
        fun whole(p: Play) = (listOf(listOf(Errors.stamp(p.at), if (p.live) tr(R.string.mon_channel) else tr(R.string.mon_film), p.account).filter { it.isNotEmpty() }.joinToString("  ·  ") + "\n" + line(p) +
            (if (p.speed > 0) tr(R.string.mon_speed, Judge.number(p.speed)) else "")) +
            p.events.asReversed().map { e -> listOf("${Errors.stamp(e.at)}  ${e.text}", tr(R.string.mon_blamed, e.blame.label, e.why), e.detail).filter { it.isNotEmpty() }.joinToString("\n") }).joinToString("\n\n")

        /** The answer to "who is to blame" for the last day. */
        fun summary(all: List<Play>, now: Long = System.currentTimeMillis()): String {
            val day = all.flatMap { it.events }.filter { it.at > now - 86_400_000L }
            return if (all.isEmpty()) tr(R.string.mon_nothing) else if (day.isEmpty()) tr(R.string.mon_day_fine)
            else tr(R.string.mon_day, Blame.count(day.map { it.blame }))
        }
    }
}
