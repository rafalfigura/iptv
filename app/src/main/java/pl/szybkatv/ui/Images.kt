package pl.szybkatv.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.view.View
import android.widget.ImageView
import pl.szybkatv.core.Contrast
import pl.szybkatv.core.ImageQueue
import pl.szybkatv.data.Halted
import pl.szybkatv.data.HttpError
import pl.szybkatv.data.Tmdb
import pl.szybkatv.data.Vpn
import pl.szybkatv.R
import pl.szybkatv.tr
import java.io.File

private val KNOWN = listOf("tmdb.org", "picons.top", "fastpic.org", "wikimedia.org", "fwcdn.pl", "gstatic.com", "epg.ovh", "media-amazon.com")
private const val SHADE = 0xBF000000.toInt()
/** A muted light plate under a dark logo. */
private const val PLATE = 0xFFD3D9E2.toInt()

/**
 * Posters and logos: memory, then disk (shared with TMDB, up to 1 GB together), then network. [ImageQueue] sets the order:
 * the selected tile, the rest of its row, the rest of the screen, and only then what may show up in a moment.
 */
class Images(private val context: Context, private val tmdb: Tmdb) {
    private val main = Handler(Looper.getMainLooper())
    private val memory = object : LruCache<String, Bitmap>((Runtime.getRuntime().maxMemory() / 6).toInt()) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    /** Until when not to try a given address after network trouble. */
    private val failed = java.util.concurrent.ConcurrentHashMap<String, Long>()
    private val pool = java.util.concurrent.Executors.newFixedThreadPool(SLOTS) { r ->
        // A lower priority than the interface: decoding must not take time away from scrolling.
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "obrazki")
    }

    /** A request of one tile; without [view] it is a picture in reserve or for a view that draws many at once. */
    private class Ask(val view: View?, val key: String, val urls: List<String>, val w: Int, val h: Int, val tier: Int, val make: (Bitmap, String) -> Bitmap?, val show: (Bitmap) -> Unit) {
        @Volatile var dead = false
        @Volatile var cancel: (() -> Unit)? = null
    }

    private val asks = java.util.WeakHashMap<View, Ask>()
    private var spare = emptyMap<String, Ask>()
    private val queue = ImageQueue<Ask>(SLOTS, ::rank, { a -> pool.execute { run(a) } }, { it.cancel?.invoke() }, System::currentTimeMillis)
    private val pump = Runnable { pumping = false; plan() }
    private val later = Runnable { plan() }
    private var pumping = false
    private var since = 0L
    private val fromNet = java.util.concurrent.atomic.AtomicInteger()
    private val shown = java.util.concurrent.atomic.AtomicInteger()

    init { pool.execute { File(context.cacheDir, "img").deleteRecursively() } } // the old separate cover directory

    private val watch = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(v: View) = wake()
        override fun onViewDetachedFromWindow(v: View) = Unit
    }

    /** Something moved or came back on screen: sets the order again. Main thread only. */
    fun wake() { if (!pumping) { pumping = true; main.post(pump) } }

    private fun plan() {
        main.removeCallbacks(later)
        val next = queue.pump()
        if (next >= 0) main.postDelayed(later, next + 20)
        if (since > 0 && queue.busy == 0) {
            android.util.Log.i("SzybkaTV", "Obrazki: ${shown.getAndSet(0)} w ${android.os.SystemClock.elapsedRealtime() - since} ms, z sieci ${fromNet.getAndSet(0)}, czeka ${queue.waiting}")
            since = 0
        }
    }

    private val at = IntArray(2)
    private fun rank(a: Ask): Int {
        val v = a.view ?: return a.tier * TIER
        if (a.dead || !v.isAttachedToWindow || v.windowVisibility != View.VISIBLE || !v.isShown) return ImageQueue.NEVER
        v.getLocationInWindow(at)
        val root = v.rootView
        val x = at[0]; val y = at[1]
        val near = (v.parent as? android.view.ViewGroup)?.hasFocus() == true
        val seen = x + v.width > 0 && x < root.width && y + v.height > 0 && y < root.height
        val tier = when {
            seen && (v.isFocused || near && v.isSelected) -> 0
            seen -> if (near) 1 else 2
            near -> 3
            y >= 0 -> 4
            else -> 5
        }
        return tier * TIER + y.coerceIn(0, 2999) * 2000 + x.coerceIn(0, 1999)
    }

    private fun request(a: Ask, clear: () -> Unit) {
        val view = a.view!!
        val old = asks[view]
        if (old?.key == a.key) return
        if (old != null) { old.dead = true; queue.drop(old) } else view.addOnAttachStateChangeListener(watch)
        asks[view] = a
        val hit = memory.get(a.key)
        if (hit != null) return a.show(hit)
        clear()
        if (a.urls.isNotEmpty()) want(a)
    }

    private fun want(a: Ask) {
        if (since == 0L) since = android.os.SystemClock.elapsedRealtime()
        queue.want(a); wake()
    }

    private fun usable(urls: List<String>) = urls.filter { it.startsWith("http") || it.startsWith("tmdb") && tmdb.enabled }

    /** In the background: the first working address. Network trouble postpones the request, and a missing picture closes it. */
    private fun run(a: Ask) {
        var bmp: Bitmap? = memory.get(a.key)
        var again: Long? = null
        if (bmp == null && !a.dead) for (u in a.urls) {
            val wait = failed[u] ?: 0
            if (wait > System.currentTimeMillis()) { again = minOf(again ?: wait, wait); continue }
            try {
                bmp = raw(u, a.w, a.h) { a.cancel = it }?.let { r -> try { a.make(r, u) } catch (e: OutOfMemoryError) { null } }
                if (bmp != null) break
            } catch (e: Exception) {
                // The account server is busy with playback: a fallback picture now, and the same address again after the film.
                val pause = when (e) { is Halted -> 10_000L; is Vpn.Blocked -> 5_000L; else -> 180_000L }
                val t = System.currentTimeMillis() + pause
                if (pause > 10_000) { failed[u] = t; note(u, e) }
                again = minOf(again ?: t, t)
                if (e is Vpn.Blocked) break
            }
        }
        bmp?.let { it.prepareToDraw(); memory.put(a.key, it) }
        val b = bmp; val next = again
        main.post {
            a.cancel = null
            queue.done(a, if (a.dead || b != null) null else next)
            if (b != null && !a.dead) { shown.incrementAndGet(); a.show(b) }
            plan()
        }
    }

    /** Only the name of a known picture service; the IPTV server address must not go to the log. */
    private fun note(url: String, e: Exception) {
        val host = if (url.startsWith("tmdb")) "tmdb.org" else android.net.Uri.parse(url).host.orEmpty()
        android.util.Log.i("SzybkaTV", "Okładka: ${(e.cause ?: e).javaClass.simpleName} ${(e as? HttpError)?.code ?: ""} ${if (KNOWN.any(host::endsWith)) host else "inny serwer"}")
        // Which picture it was is not worth it: there are hundreds of them.
        (context as? pl.szybkatv.App)?.errors?.add(pl.szybkatv.data.Errors.Area.IMAGES, tr(R.string.image_failed), e, title = tr(R.string.step_server) + (KNOWN.firstOrNull(host::endsWith)?.substringBefore('.') ?: tr(R.string.other_low)))
    }

    /** [spare] is a second address when the first does not work; "tmdb:…" means a cover from TMDB. */
    fun load(view: ImageView, url: String, width: Int, height: Int, spare: String = "") =
        request(Ask(view, "$url@$width", usable(listOf(url, spare)).distinct(), width, height, 2, { b, _ -> b }) { view.setImageBitmap(it) }) { view.setImageBitmap(null) }

    /** A view that draws by itself and gets a picture ready to the pixel. */
    interface Canvas { fun show(b: Bitmap?) }

    /** POSTER and WIDE fill the whole field, LOGO fits in it without cropping. */
    enum class Style { POSTER, WIDE, LOGO }

    /** What a tile shows and in what size. */
    class Art(val urls: List<String>, val style: Style, val w: Int, val h: Int, /** The last resort: a channel logo, shown whole on a dark field. */ val logo: String = "") { val key get() = "${urls.firstOrNull().orEmpty()}@$style$w" }

    /** The first working address. Cropping, rounding and the shadow are made in the background, so that drawing is plain copying. */
    fun art(view: Canvas, art: Art) = request(ask(view as View, art, 2) { view.show(it) }) { view.show(null) }

    private fun ask(view: View?, art: Art, tier: Int, show: (Bitmap) -> Unit) = Ask(view, art.key, usable(art.urls + art.logo), art.w, art.h, tier, { b, u -> if (u == art.logo && u !in art.urls) badge(b, art.w, art.h) else finish(b, art.style, art.w, art.h) }, show)

    /** The tile shows nothing now. */
    fun forget(view: View) { asks.remove(view)?.let { it.dead = true; queue.drop(it); view.removeOnAttachStateChangeListener(watch) } }

    /** A few pictures about to enter the screen; previous ones not yet started are no longer needed. */
    fun ahead(list: List<Art>) {
        val new = list.filter { memory.get(it.key) == null }.associate { it.key to (spare[it.key] ?: ask(null, it, 3) {}) }
        for ((k, a) in spare) if (k !in new) { a.dead = true; queue.drop(a) }
        for ((k, a) in new) if (k !in spare) want(a)
        spare = new
    }

    private val soon = HashSet<String>()

    /** Pictures of screens one press away, after everything that is on this one. */
    fun preload(list: List<Art>) {
        for (a in list) if (memory.get(a.key) == null && soon.add(a.key)) want(ask(null, a, 6) { soon.remove(a.key) })
    }

    /** A 16:9 thumbnail for the launcher rows, written to [to]. Call off the main thread. */
    fun still(i: pl.szybkatv.data.Item, to: File): Boolean {
        val w = 480; val h = 270
        val live = i.kind == pl.szybkatv.core.Kind.LIVE
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        c.drawColor(CARD)
        val boxW = if (live) w * 6 / 10 else w; val boxH = if (live) h * 6 / 10 else h
        val art = try {
            i.pictures(true).filter { it.startsWith("http") || it.startsWith("tmdb") && tmdb.enabled }.firstNotNullOfOrNull { u ->
                raw(u, boxW, boxH) {}?.let { if (live) logo(it, boxW, boxH) else crop(it, w, h) }
            }
        } catch (e: java.io.IOException) { return false } // without Surfshark it will try next time
        if (art != null) c.drawBitmap(art, (w - art.width) / 2f, (h - art.height) / 2f, null)
        else {
            val p = android.text.TextPaint(Paint.ANTI_ALIAS_FLAG).apply { color = -1; textSize = 40f; typeface = android.graphics.Typeface.DEFAULT_BOLD }
            val t = android.text.StaticLayout.Builder.obtain(i.name, 0, i.name.length, p, w - 60).setAlignment(android.text.Layout.Alignment.ALIGN_CENTER)
                .setMaxLines(3).setEllipsize(android.text.TextUtils.TruncateAt.END).build()
            c.translate(30f, (h - t.height) / 2f); t.draw(c)
        }
        val tmp = File(to.path + ".tmp")
        tmp.outputStream().use { out.compress(Bitmap.CompressFormat.JPEG, 88, it) }
        return tmp.renameTo(to)
    }

    private fun crop(raw: Bitmap, w: Int, h: Int): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val s = maxOf(w.toFloat() / raw.width, h.toFloat() / raw.height)
        android.graphics.Canvas(out).drawBitmap(raw, Matrix().apply { setScale(s, s); postTranslate((w - raw.width * s) / 2, (h - raw.height * s) * if (raw.height > raw.width) 0.25f else 0.5f) }, Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    /** A channel logo in place of a picture: in the upper part of the field, because the caption is at the bottom. */
    private fun badge(raw: Bitmap, w: Int, h: Int): Bitmap? {
        val small = logo(raw, w / 2, h * 2 / 5) ?: return null
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        c.drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = CARD })
        c.drawBitmap(small, (w - small.width) / 2f, (h * 0.36f - small.height / 2f).coerceAtLeast(0f), null)
        return out
    }

    private fun finish(raw: Bitmap, style: Style, w: Int, h: Int): Bitmap? {
        if (style == Style.LOGO) return logo(raw, w, h)
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val scale = maxOf(w.toFloat() / raw.width, h.toFloat() / raw.height)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        paint.shader = BitmapShader(raw, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            setLocalMatrix(Matrix().apply {
                setScale(scale, scale)
                // A vertical poster in a horizontal field shows its top, because faces are usually there.
                postTranslate((w - raw.width * scale) / 2, (h - raw.height * scale) * if (raw.height > raw.width) 0.25f else 0.5f)
            })
        }
        val c = android.graphics.Canvas(out)
        c.drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, paint)
        if (style == Style.WIDE) {
            // 75% black under the text: white text has over 4.5:1 even on a completely white photo.
            val top = h * 0.3f
            paint.shader = LinearGradient(0f, top, 0f, h.toFloat(), intArrayOf(0, SHADE, SHADE), floatArrayOf(0f, 0.36f, 1f), Shader.TileMode.CLAMP)
            c.drawRoundRect(0f, 0f, w.toFloat(), h.toFloat(), radius, radius, paint)
        }
        return out
    }

    /** A logo without empty margins. Small files are barely enlarged, because pixels would show. A plate only for illegible ones. */
    private fun logo(raw: Bitmap, w: Int, h: Int): Bitmap? {
        val src = if (raw.width > w * 2 || raw.height > h * 2) (minOf(w * 2f / raw.width, h * 2f / raw.height)).let {
            Bitmap.createScaledBitmap(raw, maxOf(1, (raw.width * it).toInt()), maxOf(1, (raw.height * it).toInt()), true) } else raw
        val all = IntArray(src.width * src.height)
        src.getPixels(all, 0, src.width, 0, 0, src.width, src.height)
        var l = src.width; var t = src.height; var r = -1; var b = -1
        for (y in 0 until src.height) for (x in 0 until src.width) if (all[y * src.width + x] ushr 24 > 24) {
            if (x < l) l = x; if (x > r) r = x; if (y < t) t = y; if (y > b) b = y
        }
        if (r < l) return null
        val iw = r - l + 1; val ih = b - t + 1
        val px = IntArray(iw * ih) { all[(t + it / iw) * src.width + l + it % iw] }
        val plate = Contrast.needsPlate(px, iw, ih, CARD, PLATE)
        val pad = if (plate) radius * 0.6f else 0f
        val fit = minOf((w - 2 * pad) / iw, (h - 2 * pad) / ih)
        val scale = if (fit > 1.5f) 1.2f else fit
        val dw = iw * scale; val dh = ih * scale
        val out = Bitmap.createBitmap(Math.ceil((dw + 2 * pad).toDouble()).toInt(), Math.ceil((dh + 2 * pad).toDouble()).toInt(), Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        if (plate) { paint.color = PLATE; c.drawRoundRect(0f, 0f, out.width.toFloat(), out.height.toFloat(), radius * 0.7f, radius * 0.7f, paint); paint.color = -1 }
        // The corners of a logo with its own background are slightly rounded; the others are not affected.
        paint.shader = BitmapShader(src, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { setLocalMatrix(Matrix().apply { setTranslate(-l.toFloat(), -t.toFloat()); postScale(scale, scale); postTranslate(pad, pad) }) }
        val round = if (plate) 0f else radius * 0.4f
        c.drawRoundRect(pad, pad, pad + dw, pad + dh, round, round, paint)
        return out
    }

    private val radius = 8 * context.resources.displayMetrics.density

    private val waiting = HashSet<String>()

    /** A picture for a view that draws by itself: at once from memory, or null and [done] when it loads. Main thread only. */
    fun bitmap(url: String, size: Int, done: () -> Unit): Bitmap? {
        val key = "$url@$size"
        memory.get(key)?.let { return it }
        if (url.startsWith("http") && waiting.add(key)) want(Ask(null, key, listOf(url), size, size, 2, { b, _ -> b }) { waiting -= key; done() })
        return null
    }

    /** At most two pictures at once during a film, so as not to take its bandwidth or processor. */
    fun playing(on: Boolean) { queue.slots = if (on) 2 else SLOTS; if (!on) forgetFailures() }

    /** After the network comes back it is worth trying again. */
    fun forgetFailures() { failed.clear(); main.post { queue.retryAll(); plan() } }

    /** The picture at an address; null when it certainly does not exist. Throws an exception on network trouble. */
    private fun raw(url: String, w: Int, h: Int, cancel: (() -> Unit) -> Unit): Bitmap? {
        if (url.startsWith("tmdbp:")) return face(url.removePrefix("tmdbp:"), w)
        if (url.startsWith("tmdb")) return poster(url, w, h)
        val path = TMDB.find(url)?.groupValues?.get(1)
        if (path != null) return poster(path, w, h, wide = w > h)
        val bytes = tmdb.foreign(url, cancel) { fromNet.incrementAndGet() } ?: return null
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var sample = 1
        while (o.outWidth / (sample * 2) >= w && o.outHeight / (sample * 2) >= h) sample *= 2
        return (try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) } catch (e: OutOfMemoryError) { null })
            ?: run { tmdb.broken(url); null }
    }

    /** A person; their photos have other sizes than posters. */
    private fun face(path: String, w: Int): Bitmap? {
        val size = if (w > 240) "h632" else "w185"
        val bytes = tmdb.image(path, size) { fromNet.incrementAndGet() } ?: return null
        val bmp = try { BitmapFactory.decodeByteArray(bytes, 0, bytes.size) } catch (e: OutOfMemoryError) { null }
        if (bmp == null) tmdb.forgetImage(path, size)
        return bmp
    }

    private fun poster(url: String, w: Int, h: Int): Bitmap? {
        if (url.startsWith("tmdbs:")) {
            val e = url.split(':', limit = 7)
            return tmdb.still(e[1].toInt(), e[2].toInt(), e[3].toInt(), e[4].toInt(), e[5].toInt(), e[6]).let { if (it.isEmpty()) null else poster(it, w, h, true) }
        }
        val p = url.split(':', limit = 5)
        val wide = p[0] == "tmdbw"
        val path = tmdb.picture(p[1].toInt(), p[4], p[3].toInt(), wide, p[2].toInt())
        return if (path.isEmpty()) null else poster(path, w, h, wide)
    }

    /** The smallest size that is enough; a big poster from the provider also goes this way, because its original is several times heavier. */
    private fun poster(path: String, w: Int, h: Int, wide: Boolean): Bitmap? {
        val size = if (wide) "w780" else if (w > 370) "w500" else "w342"
        val bytes = tmdb.image(path, size) { fromNet.incrementAndGet() } ?: return null
        val bmp = try {
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply {
                inSampleSize = if (wide) { if (w * 2 <= 780) 2 else 1 } else if (w * 2 <= 342 && h * 2 <= 513) 2 else 1
            })
        } catch (e: OutOfMemoryError) { null }
        if (bmp == null) tmdb.forgetImage(path, size)
        return bmp
    }

    private companion object {
        const val SLOTS = 6
        const val TIER = 10_000_000
        val TMDB = Regex("""^https?://image\.tmdb\.org/t/p/[^/]+(/[\w-]+\.\w+)$""")
    }
}
