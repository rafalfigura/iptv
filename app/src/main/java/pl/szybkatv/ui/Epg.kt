package pl.szybkatv.ui

import pl.szybkatv.App
import pl.szybkatv.R
import pl.szybkatv.data.Item
import pl.szybkatv.data.Programme
import pl.szybkatv.data.Xtream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import pl.szybkatv.tr

/** "Now" and "next" for a channel; asks the server only about the channel under the cursor. */
object Epg {
    private val cache = HashMap<String, List<Programme>>()
    private val hour = SimpleDateFormat("HH:mm", Locale.ROOT)

    /** What is already known, without asking the server. */
    fun known(item: Item) = cache[item.key]?.let(::text).orEmpty()

    fun load(app: App, item: Item, done: (String) -> Unit) {
        cache[item.key]?.let { if (it.isNotEmpty() && it[0].end > System.currentTimeMillis()) return done(text(it)) }
        app.read {
            val list = app.guide.day(item.key, 2)
            app.ui { if (list.isEmpty()) ask(app, item, done) else { cache[item.key] = list; done(text(list)) } }
        }
    }

    /** When the downloaded guide does not know the channel, the playlist server can still be asked. */
    private fun ask(app: App, item: Item, done: (String) -> Unit) {
        app.net {
            val source = app.db.source(item.source)
            val list = if (source?.xtream == true) try { Xtream.epg(source, item.url) } catch (e: Exception) { app.errors.add(pl.szybkatv.data.Errors.Area.GUIDE, tr(R.string.channel_guide_failed), e, source.name, item.name); emptyList() } else emptyList()
            app.ui {
                cache[item.key] = list
                done(text(list))
            }
        }
    }

    private fun text(list: List<Programme>): String {
        val now = System.currentTimeMillis()
        val rest = list.filter { it.end > now }
        val a = rest.getOrNull(0) ?: return ""
        val b = rest.getOrNull(1)
        return "${hour.format(Date(a.start))}–${hour.format(Date(a.end))}  ${a.title}" +
            if (b == null) "" else tr(R.string.epg_then, hour.format(Date(b.start)), b.title)
    }
}
