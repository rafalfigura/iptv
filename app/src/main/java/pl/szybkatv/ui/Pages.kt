package pl.szybkatv.ui

import android.util.LruCache
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.TextView
import pl.szybkatv.App
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Quality
import pl.szybkatv.data.Item
import pl.szybkatv.data.Programme

/** Knows only identifiers; fetches rows from the database in batches for the visible part. */
abstract class Pages(private val app: App) : BaseAdapter() {
    var ids = LongArray(0)
        private set
    private val cache = LruCache<Long, Item>(800)
    private val asked = HashSet<Int>()
    private var version = 0

    fun show(newIds: LongArray, fresh: Boolean) {
        ids = newIds
        version++
        asked.clear()
        if (fresh) cache.evictAll()
        notifyDataSetChanged()
    }

    fun at(position: Int): Item? {
        val id = ids.getOrNull(position) ?: return null
        cache.get(id)?.let { return it }
        val page = position / PAGE
        if (asked.add(page)) {
            val from = page * PAGE
            val slice = ids.copyOfRange(from, minOf(from + PAGE, ids.size)).asList()
            val v = version
            app.read {
                val rows = app.db.items(slice)
                app.ui {
                    if (v == version) {
                        rows.forEach { cache.put(it.id, it) }
                        asked.remove(page)
                        if (rows.isNotEmpty()) notifyDataSetChanged()
                    }
                }
            }
        }
        return null
    }

    fun known(id: Long): Item? = cache.get(id)

    fun reload(id: Long) = app.read {
        val item = app.db.item(id)
        app.ui { if (item != null) { cache.put(id, item); notifyDataSetChanged() } }
    }

    override fun getCount() = ids.size
    override fun getItem(position: Int): Any? = at(position)
    override fun getItemId(position: Int) = ids.getOrElse(position) { -1L }
    override fun hasStableIds() = true

    private companion object { const val PAGE = 40 }
}

class ChannelAdapter(private val app: App, private val compact: Boolean = false) : Pages(app) {
    private class Holder(val number: TextView, val logo: ImageView, val name: TextView, val badge: TextView)

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val c = parent.context
        val v = convertView ?: run {
            val h = Holder(
                c.label(size = 14f, color = DIM), ImageView(c).apply { scaleType = ImageView.ScaleType.FIT_CENTER },
                c.label(size = 17f), c.label(size = 13f, color = DIM)
            )
            c.row().apply {
                setPadding(c.dp(10), c.dp(5), c.dp(14), c.dp(5))
                addView(h.number, params(c.dp(46), WRAP))
                addView(h.logo, params(c.dp(52), c.dp(34), right = c.dp(12)))
                addView(h.name, params(0, WRAP, 1f))
                addView(h.badge, params(WRAP, WRAP, left = c.dp(8)))
                tag = h
            }
        }
        val h = v.tag as Holder
        val item = at(position)
        h.number.text = (position + 1).toString()
        h.name.text = item?.name ?: "…"
        h.badge.text = if (item == null) "" else listOf(
            app.tag(item), if (item.fav) "★" else "", Quality.label(item.quality), if (compact) "" else item.region
        ).filter { it.isNotEmpty() }.joinToString("  ")
        app.images.load(h.logo, item?.logo.orEmpty(), c.dp(52), c.dp(34))
        return v
    }
}

/** A grid of tiles for a whole category. */
class TileAdapter(private val app: App, private val look: Look, private val width: Int) : Pages(app) {
    private val now = HashMap<String, Programme?>()

    override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
        val v = convertView as? Tile ?: Tile(app, parent.context, look, width, frame = false).apply {
            layoutParams = android.widget.AbsListView.LayoutParams(MATCH, app.dp(look.height))
        }
        val i = at(position)
        v.bind(i, i?.let { now[it.key] }, if (i == null) null else if (look == Look.RECENT) Tile.progress(i) else null)
        if (i != null && i.kind == Kind.LIVE && i.key !in now) ask(i.key)
        return v
    }

    private val wanted = LinkedHashSet<String>()

    /** Tiles from one screen refresh ask together. */
    private fun ask(key: String) {
        now[key] = null
        if (!wanted.add(key) || wanted.size > 1) return
        app.ui {
            val keys = wanted.toList(); wanted.clear()
            app.read { val found = app.guide.now(keys); app.ui { if (found.isNotEmpty()) { now.putAll(found); notifyDataSetChanged() } } }
        }
    }
}
