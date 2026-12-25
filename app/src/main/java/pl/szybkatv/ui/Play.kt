package pl.szybkatv.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.widget.Toast
import pl.szybkatv.App
import pl.szybkatv.core.Kind
import pl.szybkatv.data.Details
import pl.szybkatv.data.Episode
import pl.szybkatv.data.Item
import pl.szybkatv.data.Xtream

/** The one place playback starts from. */
object Play {
    fun open(activity: Activity) = activity.startActivity(Intent(activity, PlayerActivity::class.java))

    /** Off the main thread; null when the server does not answer. */
    fun details(app: App, i: Item): Details? {
        val source = app.db.source(i.source) ?: return null
        return try {
            when {
                !source.xtream -> Details("", "", if (i.kind == Kind.SERIES) app.db.episodes(i.id) else emptyList())
                i.kind == Kind.SERIES -> Xtream.series(source, i.url, app.db)
                else -> Xtream.movie(source, i.url)
            }
        } catch (e: Exception) {
            null
        }
    }

    fun queue(show: Item, all: List<Episode>) = all.map {
        Playable("${show.name} · S${it.season} O${it.number}",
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
    fun click(activity: Activity, i: Item, live: List<Long> = listOf(i.id), ask: Boolean = true) {
        val app = activity.app
        if (i.kind == Kind.LIVE) {
            PlayQueue.live(live.toLongArray(), live.indexOf(i.id).coerceAtLeast(0))
            return open(activity)
        }
        if (i.kind == Kind.SERIES) Toast.makeText(activity, "Wczytuję odcinki…", Toast.LENGTH_SHORT).show()
        app.net {
            if (i.kind == Kind.MOVIE) {
                val p = PlayQueue.of(app, i) ?: return@net
                return@net app.ui { if (!activity.isDestroyed) { PlayQueue.vod(listOf(p), 0, ask = ask); open(activity) } }
            }
            val show = app.db.item(app.db.continued(i.id)) ?: i
            val all = details(app, show)?.episodes
            val e = all?.let(::next)
            app.ui {
                if (activity.isDestroyed) return@ui
                if (all == null) Toast.makeText(activity, "Nie udało się pobrać odcinków", Toast.LENGTH_LONG).show()
                else if (e == null) Toast.makeText(activity, "Ten serial nie ma jeszcze odcinków", Toast.LENGTH_LONG).show()
                else { PlayQueue.vod(queue(show, all), all.indexOf(e), ask = ask); open(activity) }
            }
        }
    }

    /**
     * Held OK on a tile or a result. At the top is what concerns the place, so that a second OK is enough:
     * [more] (e.g. removing from recently played), and on the list of favourites ([favourites]) and "To watch" ([watch]) removing from that list.
     */
    fun menu(activity: Activity, i: Item, more: List<Pair<String, () -> Unit>> = emptyList(), favourites: Boolean = false, watch: Boolean = false, end: List<Pair<String, () -> Unit>> = emptyList(), changed: (Item?) -> Unit) {
        val app = activity.app
        app.read {
            val item = app.db.item(i.id) ?: return@read
            val cat = app.db.categoryOf(item.id)
            app.ui {
                if (activity.isFinishing) return@ui
                val options = ArrayList<Pair<String, () -> Unit>>()
                val favourite: Pair<String, () -> Unit> = (if (item.fav) "Usuń z ulubionych" else "Dodaj do ulubionych") to {
                    app.write { app.db.setFavourite(item.key, !item.fav); val new = app.db.item(item.id); app.ui { said(app, !item.fav); changed(new) } }
                }
                val details: Pair<String, () -> Unit> = when (item.kind) { Kind.LIVE -> "Program dnia"; Kind.MOVIE -> "Szczegóły"; else -> "Odcinki" } to {
                    if (item.kind == Kind.LIVE) schedule(activity, item)
                    else activity.startActivity(Intent(activity, DetailActivity::class.java).putExtra("id", item.id))
                }
                val later: Pair<String, () -> Unit>? = if (item.kind == Kind.LIVE) null else (if (item.watch) "Usuń z do obejrzenia" else "Dodaj do obejrzenia") to {
                    app.write { app.db.setWatch(item.key, !item.watch); val new = app.db.item(item.id); app.ui { saidWatch(app, !item.watch); changed(new) } }
                }
                val first = favourites && item.fav
                val firstLater = watch && item.watch && later != null
                options += more
                if (firstLater) options += later!!
                if (first) options += favourite
                // A channel has two guides; favourites stand between them, because "Programme of the day" is only a shortcut to the first one.
                if (item.kind == Kind.LIVE) { options += "Program TV" to { GuideActivity.open(activity, item.id) }; if (!first) options += favourite; options += details }
                else { options += details; if (!first) options += favourite; if (!firstLater) options += later!! }
                if (cat != null) options += "Ukryj kategorię „${cat.name}”" to {
                    app.write { app.db.hideCategory(cat.id); app.ui { Toast.makeText(activity, "Ukryta. Przywrócisz ją w „Wszystkie kategorie”.", Toast.LENGTH_LONG).show(); changed(null) } }
                }
                options += end
                AlertDialog.Builder(activity).setTitle(item.name).setItems(options.map { it.first }.toTypedArray()) { _, n -> options[n].second() }.show().ignoreHeldOk()
            }
        }
    }

    fun said(app: App, fav: Boolean) = Toast.makeText(app, if (fav) "Dodano do ulubionych" else "Usunięto z ulubionych", Toast.LENGTH_SHORT).show()

    fun saidWatch(app: App, on: Boolean) = Toast.makeText(app, if (on) "Dodano do obejrzenia" else "Usunięto z do obejrzenia", Toast.LENGTH_SHORT).show()

    /** "Usuń z ostatnio odtwarzanych". */
    fun forget(app: App, i: Item, done: () -> Unit) = app.write {
        app.db.forgetPlayed(listOf(i.key))
        app.ui { app.changed(); done() }
        // Episodes from an account are known only to the server, so their progress is cleared after the episode list is fetched.
        if (i.kind == Kind.SERIES && app.db.source(i.source)?.xtream == true && app.vpn.connected) app.net {
            details(app, i)?.episodes?.let { all -> app.write { app.db.forgetPlayed(all.map { it.key }) } }
        }
    }

    fun schedule(activity: Activity, item: Item) {
        val app = activity.app
        app.read {
            val list = app.guide.day(item.key)
            app.ui {
                if (activity.isFinishing) return@ui
                val b = AlertDialog.Builder(activity).setTitle(item.name)
                if (list.isEmpty()) b.setMessage("Nie ma programu dla tego kanału.")
                else b.setItems(list.map { "${hour(it.start)}  ${it.title}" }.toTypedArray()) { _, n ->
                    AlertDialog.Builder(activity).setTitle(list[n].title).setMessage("${hours(list[n])}\n\n${list[n].text.ifEmpty { "Brak opisu." }}").show()
                }
                b.show()
            }
        }
    }

    /** A random item from [ids]; when it does not play, the player reaches for another, at most three altogether. */
    fun random(activity: Activity, ids: LongArray, live: LongArray) {
        val app = activity.application as App
        if (ids.isEmpty()) return Toast.makeText(activity, "Nie ma z czego losować", Toast.LENGTH_SHORT).show()
        val picks = LinkedHashSet<Long>()
        repeat(20) { if (picks.size < 3) picks += ids.random() }
        PlayQueue.spare = picks.toMutableList()
        PlayQueue.spareLive = live
        app.net {
            val ok = nextSpare(app)
            app.ui {
                if (activity.isDestroyed) return@ui
                if (ok) open(activity) else Toast.makeText(activity, "Nie udało się nic wylosować", Toast.LENGTH_SHORT).show()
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
