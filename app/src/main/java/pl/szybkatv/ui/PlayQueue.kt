package pl.szybkatv.ui

import pl.szybkatv.App
import pl.szybkatv.data.Item

class Playable(
    val title: String, val url: String, val key: String, val userAgent: String, val referer: String,
    /** A second address of the same channel (HLS), when the first does not work. */
    val fallback: String = "",
    /** The series an episode belongs to, so that it goes to "Recently played". */
    val parentKey: String = "",
    /** A short episode label, e.g. "S1 O4". */
    val episode: String = "",
    val item: Item? = null,
    val show: Item? = null,
    val part: pl.szybkatv.data.Episode? = null,
)

/** What is playing and what is next: channels from the current list or episodes. */
object PlayQueue {
    var channels: LongArray? = null
        private set
    private var fixed = emptyList<Playable>()
    var index = 0
    /** Whether to ask about resuming before the start; concerns only an item chosen manually. */
    var ask = false
    /** Start from the beginning without a question; counts once. */
    var restart = false
    var random = false
        private set
    /** Spare items for "Play random" and channels that can be jumped through afterwards. */
    @Volatile var spare = mutableListOf<Long>()
    @Volatile var spareLive = LongArray(0)

    val isLive get() = channels != null
    fun peek(i: Int): Playable? = fixed.getOrNull(i)
    val size get() = channels?.size ?: fixed.size

    fun live(ids: LongArray, start: Int, random: Boolean = false) {
        channels = ids; fixed = emptyList(); index = start; ask = false; restart = false; set(random)
    }

    fun vod(list: List<Playable>, start: Int, ask: Boolean, random: Boolean = false, restart: Boolean = false) {
        channels = null; fixed = list; index = start; this.ask = ask; set(random); this.restart = restart
    }

    /** Another version in place [i]; the rest of the queue stays. */
    fun replace(i: Int, id: Long) { channels = channels?.clone()?.also { it[i] = id } }
    fun replace(i: Int, p: Playable) { fixed = fixed.toMutableList().also { it[i] = p } }

    private fun set(random: Boolean) {
        this.random = random
        if (!random) spare = mutableListOf()
    }

    /** Reads the database, so it is called off the main thread. */
    fun load(app: App, i: Int): Playable? {
        val ids = channels ?: return fixed.getOrNull(i)
        val item = ids.getOrNull(i)?.let { app.db.item(it) } ?: return null
        return of(app, item)
    }

    fun of(app: App, item: Item): Playable? {
        val s = app.db.source(item.source) ?: return null
        val ua = item.userAgent.ifEmpty { s.userAgent }
        if (!s.xtream) return Playable(item.name, item.url, item.key, ua, item.referer, item = item)
        return if (item.kind == pl.szybkatv.core.Kind.LIVE)
            Playable(item.name, s.login.live(item.url), item.key, ua, "", s.login.live(item.url, "m3u8"), item = item)
        else Playable(item.name, s.login.movie(item.url, item.ext), item.key, ua, "", item = item)
    }
}
