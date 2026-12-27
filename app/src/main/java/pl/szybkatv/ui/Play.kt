package pl.szybkatv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.widget.Toast
import pl.szybkatv.App
import pl.szybkatv.core.Airing
import pl.szybkatv.core.Airings
import pl.szybkatv.core.DiskCache
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Reminder
import pl.szybkatv.core.Reminding
import pl.szybkatv.core.Seek
import pl.szybkatv.core.Showing
import pl.szybkatv.data.Account
import pl.szybkatv.data.Details
import pl.szybkatv.data.Episode
import pl.szybkatv.data.Errors
import pl.szybkatv.data.Halted
import pl.szybkatv.data.HttpError
import pl.szybkatv.data.Item
import pl.szybkatv.data.Programme
import pl.szybkatv.data.Vpn
import pl.szybkatv.data.Xtream
import pl.szybkatv.R
import pl.szybkatv.tr

/** The one place playback starts from. */
object Play {
    fun open(activity: Activity) = activity.startActivity(Intent(activity, PlayerActivity::class.java))

    /** What the server gave, or why it gave nothing. [show] is the version it comes from; [why] may also accompany a saved, older list. */
    class Fetched(val show: Item, val details: Details?, val why: String = "")

    /** Off the main thread; null when the server does not answer. */
    fun details(app: App, i: Item): Details? = fetch(app, i, others = false).details

    /**
     * Asks the account server, once more after a calm pause when the network failed, then reaches for the list saved last time,
     * and finally for the same thing on another account that is switched on.
     */
    fun fetch(app: App, i: Item, others: Boolean = true): Fetched {
        val source = app.db.source(i.source) ?: return Fetched(i, null, tr(R.string.account_gone_dot))
        if (!source.xtream) return Fetched(i, carried(i, Details("", "", if (i.kind == Kind.SERIES) app.db.episodes(i.id) else emptyList())))
        val key = key(i, source)
        var why = ""
        var from = 0L
        for (attempt in 1..2) try {
            from = android.os.SystemClock.elapsedRealtime()
            if (i.kind != Kind.SERIES) return Fetched(i, Xtream.movie(source, i.url))
            val text = Xtream.seriesText(source, i.url)
            val d = Xtream.read(source, text, app.db)
            if (d.episodes.isNotEmpty()) app.episodes.put(key, text.toByteArray(), DiskCache.DAY)
            return Fetched(i, carried(i, d))
        } catch (e: Exception) {
            android.util.Log.i("SzybkaTV", "Odcinki, konto ${source.id}, próba $attempt: ${pl.szybkatv.data.Health.why(e)}")
            why = reason(source.name, e)
            app.errors.add(if (i.kind == Kind.SERIES) Errors.Area.EPISODES else Errors.Area.ACCOUNT, if (i.kind == Kind.SERIES) tr(R.string.episodes_failed) else tr(R.string.description_failed), e, source.name, i.name,
                ms = android.os.SystemClock.elapsedRealtime() - from, attempt = attempt)
            if (attempt == 2 || !again(e)) break
            Thread.sleep(PAUSE)
        }
        saved(app, i)?.let { return Fetched(i, it.details, tr(R.string.episodes_stored, why)) }
        if (others) for (o in app.db.versions(i.id)) {
            val other = app.db.item(o)?.takeIf { it.source != i.source } ?: continue
            fetch(app, other, others = false).let { if (it.details?.episodes?.isNotEmpty() == true || it.details != null && i.kind != Kind.SERIES) return it }
        }
        return Fetched(i, null, why)
    }

    /** The account data is a part of the key, because the answer belongs to it. */
    private fun key(i: Item, source: pl.szybkatv.data.Source) = "${i.key} ${source.url} ${source.user}"

    /** Episodes the account server gave last time, with the present progress; [fresh] when that was within a day. */
    class Saved(val details: Details, val fresh: Boolean)

    /** Off the main thread, without the network; null when nothing is stored. */
    fun saved(app: App, i: Item): Saved? {
        val source = (if (i.kind == Kind.SERIES) app.db.source(i.source) else null)?.takeIf { it.xtream } ?: return null
        val hit = app.episodes.get(key(i, source)) ?: return null
        return try { Saved(carried(i, Xtream.read(source, hit.bytes.toString(Charsets.UTF_8), app.db)), hit.fresh) } catch (e: Exception) { null }
    }

    /** Today's stored list is enough to play, unless everything on it has been watched: there may be a new episode by now. */
    private fun ready(app: App, show: Item): Fetched? = saved(app, show)?.takeIf { s -> s.fresh && next(s.details.episodes)?.let { !it.seen || it.pos > 0 } == true }?.let { Fetched(show, it.details) }

    private const val PAUSE = 1_500L

    /** Whether a second question makes sense: not when the server has clearly said no or Surfshark is off. */
    private fun again(e: Exception) = when (e) {
        is Vpn.Blocked, is Halted -> false
        is HttpError -> e.code >= 500 || Account.limitCode(e.code)
        else -> true
    }

    /** Without the server address. */
    fun reason(account: String, e: Exception): String = when {
        e is Vpn.Blocked -> tr(R.string.vpn_not_connected)
        e is Halted -> tr(R.string.acc_playing, account)
        e is HttpError && Account.limitCode(e.code) -> tr(R.string.acc_other_connection, account)
        e is HttpError && Account.refusal(e.code) -> tr(R.string.acc_refused, account, e.code)
        e is HttpError -> tr(R.string.acc_code, account, e.code)
        e is org.json.JSONException -> tr(R.string.acc_wrong, account)
        else -> tr(R.string.acc_silent, account)
    }

    /**
     * A series watched on another account that is now switched off: this version does not know those episodes,
     * so the one watched last there gets its position and the series goes on from it.
     */
    fun carried(show: Item, d: Details): Details {
        if (show.kind != Kind.SERIES || show.episode.isEmpty() || d.episodes.any { it.played > 0 }) return d
        val done = Seek.done(show.pos, show.dur)
        return Details(d.plot, d.info, d.episodes.map { e ->
            if ("S${e.season} O${e.number}" != show.episode) e
            else Episode(e.season, e.number, e.title, e.url, e.key, e.userAgent, e.referer, if (done) 0 else show.pos, show.dur, e.seen || done, Episode.ELSEWHERE, e.image, e.plot, e.line)
        }, d.cast)
    }

    fun queue(show: Item, all: List<Episode>) = all.map {
        Playable("${show.name} · " + pl.szybkatv.core.EpisodeText.shown("S${it.season} O${it.number}"),
            it.url, it.key, it.userAgent, it.referer, parentKey = show.key, episode = "S${it.season} O${it.number}", show = show, part = it)
    }

    /** The last watched episode, and if it is finished, the one after it. */
    fun next(all: List<Episode>): Episode? {
        val last = all.maxByOrNull { it.played }?.takeIf { it.played > 0 } ?: return all.getOrNull(all.indexOfLast { it.seen } + 1) ?: all.lastOrNull()
        return if (last.seen && last.pos == 0L) all.getOrNull(all.indexOf(last) + 1) ?: last else last
    }

    /**
     * OK on a tile or a result. A channel plays at once, an interrupted film asks about resuming,
     * a series starts from the next episode. [live] are the channels the remote then jumps through.
     * Without [ask] a film and a series start from the stopping point without a question.
     */
    private var loading = 0L

    fun click(activity: Activity, i: Item, live: List<Long> = listOf(i.id), ask: Boolean = true) {
        val app = activity.app
        if (i.kind == Kind.LIVE) {
            PlayQueue.live(live.toLongArray(), live.indexOf(i.id).coerceAtLeast(0))
            return open(activity)
        }
        if (i.kind == Kind.SERIES) {
            // Pressing OK again and again would only make a longer queue of the same questions.
            if (loading == i.id) return
            loading = i.id
        }
        app.soon {
            if (i.kind == Kind.MOVIE) {
                val p = PlayQueue.of(app, i) ?: return@soon
                return@soon app.ui { if (!activity.isDestroyed) { PlayQueue.vod(listOf(p), 0, ask = ask); open(activity) } }
            }
            val got = try {
                val show = app.db.item(app.db.continued(i.id)) ?: i
                ready(app, show) ?: run {
                    app.ui { if (!activity.isDestroyed) Toast.makeText(activity, tr(R.string.episodes_loading), Toast.LENGTH_SHORT).show() }
                    fetch(app, show)
                }
            } catch (e: Exception) {
                // Otherwise OK on this series would do nothing until the app is restarted.
                app.ui { loading = 0; if (!activity.isDestroyed) Toast.makeText(activity, tr(R.string.episodes_not_loaded), Toast.LENGTH_LONG).show() }
                throw e
            }
            val show = got.show
            val all = got.details?.episodes
            val e = all?.let(::next)
            app.ui {
                loading = 0
                if (activity.isDestroyed) return@ui
                if (all == null) AlertDialog.Builder(activity).setTitle(tr(R.string.episodes_failed)).setMessage(got.why)
                    .setPositiveButton(tr(R.string.try_again)) { _, _ -> click(activity, i, live, ask) }.setNegativeButton(tr(R.string.close), null).show()
                else if (e == null) Toast.makeText(activity, tr(R.string.episodes_none), Toast.LENGTH_LONG).show()
                else { PlayQueue.vod(queue(show, all), all.indexOf(e), ask = ask); open(activity) }
            }
        }
    }

    // --- one set of actions for menus, the search panel and the guide: the same thing has the same name everywhere ---

    fun startName(i: Item) = if (i.kind == Kind.LIVE) tr(R.string.watch) else if (Seek.canResume(i.pos, i.dur)) tr(R.string.resume) else tr(R.string.play)
    fun detailsName(i: Item) = if (i.kind == Kind.SERIES) tr(R.string.details_episodes) else tr(R.string.details)
    val GUIDE get() = tr(R.string.tv_guide)
    val DAY get() = tr(R.string.day_guide)
    val TUNE get() = tr(R.string.tune)
    val FROM_LIST get() = tr(R.string.from_list)

    fun openDetails(activity: Activity, i: Item) = activity.startActivity(Intent(activity, DetailActivity::class.java).putExtra("id", i.id))

    /** Adding to favourites or removing from them; [changed] gets the item in its new state. */
    fun favourite(app: App, i: Item, changed: (Item?) -> Unit): Pair<String, () -> Unit> = (if (i.fav) tr(R.string.fav_remove) else tr(R.string.fav_add)) to {
        app.write { app.db.setFavourite(i.key, !i.fav); val new = app.db.item(i.id); app.ui { said(app, !i.fav); changed(new) } }
    }

    /** The same for "To watch". */
    fun later(app: App, i: Item, changed: (Item?) -> Unit): Pair<String, () -> Unit> = (if (i.watch) tr(R.string.watch_remove) else tr(R.string.watch_add)) to {
        app.write { app.db.setWatch(i.key, !i.watch); val new = app.db.item(i.id); app.ui { saidWatch(app, !i.watch); changed(new) } }
    }

    /**
     * Held OK on a tile or a result. At the top is what concerns the place, so that a second OK is enough:
     * [more], and on the list of favourites ([favourites]), "To watch" ([watch]) and recently played ([forgotten], called after the removal) removing from that list.
     * [live] are the channels the remote then jumps through, as with an ordinary OK; [guide] is false in the TV guide itself.
     */
    fun menu(activity: Activity, i: Item, live: List<Long> = listOf(i.id), more: List<Pair<String, () -> Unit>> = emptyList(), favourites: Boolean = false, watch: Boolean = false,
        forgotten: (() -> Unit)? = null, guide: Boolean = true, end: List<Pair<String, () -> Unit>> = emptyList(), changed: (Item?) -> Unit) {
        val app = activity.app
        app.read {
            val item = app.db.item(i.id) ?: return@read
            val cat = app.db.categoryOf(item.id)
            val played = app.db.played(item.key) > 0
            app.ui {
                if (activity.isFinishing) return@ui
                val options = ArrayList<Pair<String, () -> Unit>>()
                val star = favourite(app, item, changed)
                val wait = if (item.kind == Kind.LIVE) null else later(app, item, changed)
                val drop: Pair<String, () -> Unit> = tr(R.string.recent_remove) to {
                    forget(app, item) { if (forgotten != null) forgotten() else app.read { val new = app.db.item(item.id); app.ui { changed(new) } } }
                }
                val first = favourites && item.fav
                val firstLater = watch && item.watch && wait != null
                options += more
                if (forgotten != null) options += drop
                if (firstLater) options += wait!!
                if (first) options += star
                options += startName(item) to { click(activity, item, live) }
                // A channel has two guides; favourites stand between them, because "Programme of the day" is only a shortcut to the first one.
                if (item.kind == Kind.LIVE) { if (guide) options += GUIDE to { GuideActivity.open(activity, item.id) }; if (!first) options += star; options += DAY to { schedule(activity, item, live) } }
                else { options += detailsName(item) to { openDetails(activity, item) }; if (!first) options += star; if (!firstLater) options += wait!! }
                if (forgotten == null && played) options += drop
                if (cat != null) options += tr(R.string.category_hide, cat.name) to {
                    app.write { app.db.hideCategory(cat.id); app.ui { Toast.makeText(activity, tr(R.string.category_hidden), Toast.LENGTH_LONG).show(); changed(null) } }
                }
                options += end
                AlertDialog.Builder(activity).setTitle(item.name).setItems(options.map { it.first }.toTypedArray()) { _, n -> options[n].second() }.show().ignoreHeldOk()
            }
        }
    }

    fun said(app: App, fav: Boolean) = Toast.makeText(app, if (fav) tr(R.string.fav_added) else tr(R.string.fav_removed), Toast.LENGTH_SHORT).show()

    fun saidWatch(app: App, on: Boolean) = Toast.makeText(app, if (on) tr(R.string.watch_added) else tr(R.string.watch_removed), Toast.LENGTH_SHORT).show()

    /** "Usuń z ostatnio odtwarzanych". */
    fun forget(app: App, i: Item, done: () -> Unit) = app.write {
        app.db.forgetPlayed(listOf(i.key))
        app.ui { app.changed(); done() }
        // Episodes from an account are known only to the server, so their progress is cleared after the episode list is fetched.
        if (i.kind == Kind.SERIES && app.db.source(i.source)?.xtream == true && app.vpn.connected) app.net {
            details(app, i)?.episodes?.let { all -> app.write { app.db.forgetPlayed(all.map { it.key }) } }
        }
    }

    /** [live] are the channels the remote jumps through after the channel is turned on from here. */
    fun schedule(activity: Activity, item: Item, live: List<Long> = listOf(item.id)) {
        val app = activity.app
        app.read {
            val list = app.guide.day(item.key)
            app.ui {
                if (activity.isFinishing) return@ui
                val b = AlertDialog.Builder(activity).setTitle(item.name)
                if (list.isEmpty()) b.setMessage(tr(R.string.channel_no_guide))
                else b.setItems(list.map { "${hour(it.start)}  ${it.title}" }.toTypedArray()) { _, n -> programme(activity, item, list[n], live) }
                b.show()
            }
        }
    }

    /** One programme of a channel: when it is on, the full description and turning the channel on. */
    fun programme(activity: Activity, item: Item, p: Programme, live: List<Long>, changed: () -> Unit = {}) {
        val now = System.currentTimeMillis()
        val b = AlertDialog.Builder(activity).setTitle(p.title)
            .setMessage("${Airings.day(p.start, now).replaceFirstChar { it.uppercase() }}, ${hours(p)}  ·  ${item.name}\n\n${p.text.ifEmpty { tr(R.string.description_none) }}")
        if (p.start <= now) b.setPositiveButton(if (now < p.end) tr(R.string.watch) else TUNE) { _, _ -> click(activity, item, live) }
        // Turning the channel on is rarely what a future broadcast is chosen for.
        else reminder(activity, item.key, item.name, p.title, p.start, p.end, changed).let { (name, act) -> b.setPositiveButton(name) { _, _ -> act() }.setNegativeButton(TUNE) { _, _ -> click(activity, item, live) } }
        b.show().ignoreHeldOk()
    }

    /** "Przypomnij" about a future broadcast, or removing the reminder. */
    fun reminder(activity: Activity, key: String, channel: String, title: String, start: Long, stop: Long, changed: () -> Unit = {}): Pair<String, () -> Unit> {
        val all = activity.app.reminders
        val on = all.has(key, start)
        return (if (on) tr(R.string.reminder_remove) else tr(R.string.remind)) to {
            if (on) all.remove(Reminder(key, channel, title, start, stop, start).id) else all.add(key, channel, title, start, stop)
            Toast.makeText(activity, if (on) tr(R.string.reminder_removed) else if (start - System.currentTimeMillis() > Reminding.LEAD) tr(R.string.remind_before) else tr(R.string.remind_at_start), Toast.LENGTH_SHORT).show()
            changed()
            if (!on) Overlay.explain(activity)
        }
    }

    fun kindOf(a: Airing) = when (a.kind) { Kind.MOVIE -> tr(R.string.movie); Kind.SERIES -> tr(R.string.series_one); else -> "" }

    /** Other broadcasts of the same title than [but], one per line. */
    fun others(a: Airing, but: Showing, now: Long, limit: Int = 4): String {
        val rest = a.showings.filter { it !== but && it.stop > now }
        val lines = rest.take(limit).map { "${Airings.time(it, now)}  ${it.channel}" }
        return if (rest.isEmpty()) "" else (listOf(tr(R.string.also)) + lines + (if (rest.size > limit) listOf(tr(R.string.and_more, rest.size - limit)) else emptyList())).joinToString("\n")
    }

    fun channel(activity: Activity, s: Showing) {
        val app = activity.app
        app.soon { val i = app.db.item(s.item); app.ui { if (i != null && !activity.isDestroyed) click(activity, i) } }
    }

    /** The item on the playlists with the title of [a]; null when there is none. Call on the search thread. */
    fun owned(app: App, a: Airing): Item? =
        // Only the same title of the same kind; a programme that is neither a film nor a series is not looked for.
        if (a.kind == Airings.OTHER) null else app.finder.same(pl.szybkatv.data.Title(listOf(Airings.base(a.title, a.kind)), a.year, if (a.kind == Airings.UNKNOWN) -1 else a.kind), pl.szybkatv.data.Home.query(app.settings).with(pl.szybkatv.data.Query.ANY))
            .firstOrNull()?.let(app.db::item)

    /** OK on a broadcast: one that is on now plays at once, a future one asks what to do. A held OK ([ask]) always asks. */
    fun airing(activity: Activity, a: Airing, ask: Boolean = false) {
        val app = activity.app
        val now = System.currentTimeMillis()
        val s = a.next(now) ?: return Toast.makeText(activity, tr(R.string.programme_over), Toast.LENGTH_SHORT).show()
        if (s.on(now) && !ask) return channel(activity, s)
        app.search {
            val text = app.guide.text(s)
            val have = owned(app, a)
            val tv = app.db.item(s.item)
            app.ui {
                if (activity.isFinishing) return@ui
                val rest = others(a, s, now, 8)
                val b = AlertDialog.Builder(activity).setTitle(a.title)
                    .setMessage(listOf(listOf(if (s.on(now)) Airings.time(s, now) else "${Airings.time(s, now)}–${Airings.hour(s.stop)}", s.channel, kindOf(a), if (a.year > 0) "${a.year}" else "").filter { it.isNotEmpty() }.joinToString("  ·  "), text.ifEmpty { tr(R.string.description_none) }, rest).filter { it.isNotEmpty() }.joinToString("\n\n"))
                    .setNeutralButton(tr(R.string.show_in_guide)) { _, _ -> GuideActivity.open(activity, s.item, s.start) }
                if (s.on(now) || tv == null) b.setPositiveButton(if (s.on(now)) tr(R.string.watch) else TUNE) { _, _ -> channel(activity, s) }
                else reminder(activity, tv.key, s.channel, a.title, s.start, s.stop).let { (name, act) -> b.setPositiveButton(name) { _, _ -> act() }.setNegativeButton(TUNE) { _, _ -> channel(activity, s) } }
                if (have != null) b.setNegativeButton(FROM_LIST) { _, _ -> click(activity, have) }
                b.show().ignoreHeldOk()
            }
        }
    }

    /** A random item from [ids]; when it does not play, the player reaches for another, at most three altogether. */
    fun random(activity: Activity, ids: LongArray, live: LongArray) {
        val app = activity.application as App
        if (ids.isEmpty()) return Toast.makeText(activity, tr(R.string.draw_empty), Toast.LENGTH_SHORT).show()
        val picks = LinkedHashSet<Long>()
        repeat(20) { if (picks.size < 3) picks += ids.random() }
        PlayQueue.spare = picks.toMutableList()
        PlayQueue.spareLive = live
        app.net {
            val ok = nextSpare(app)
            app.ui {
                if (activity.isDestroyed) return@ui
                if (ok) open(activity) else Toast.makeText(activity, tr(R.string.draw_failed), Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** Puts the next randomly picked item in the queue; call off the main thread. */
    fun nextSpare(app: App): Boolean {
        while (PlayQueue.spare.isNotEmpty()) {
            val item = app.db.item(PlayQueue.spare.removeAt(0)) ?: continue
            when (item.kind) {
                Kind.LIVE -> {
                    val at = PlayQueue.spareLive.indexOf(item.id)
                    if (at >= 0) PlayQueue.live(PlayQueue.spareLive, at, random = true) else PlayQueue.live(longArrayOf(item.id), 0, random = true)
                }
                Kind.MOVIE -> PlayQueue.vod(listOf(PlayQueue.of(app, item) ?: continue), 0, ask = false, random = true)
                else -> {
                    val all = details(app, item)?.episodes.orEmpty()
                    val e = next(all) ?: continue
                    PlayQueue.vod(queue(item, all), all.indexOf(e), ask = false, random = true)
                }
            }
            return true
        }
        return false
    }
}
