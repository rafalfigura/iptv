package pl.szybkatv

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.media.tv.TvContract
import android.net.Uri
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.annotation.RequiresApi
import pl.szybkatv.core.Kind
import pl.szybkatv.core.Seek
import pl.szybkatv.data.Home
import pl.szybkatv.data.Item
import pl.szybkatv.data.Query
import pl.szybkatv.ui.MainActivity
import java.io.File
import java.security.MessageDigest

/**
 * Rows on the TV home screen: "Recently played", "For today", "Recommended" and the system's "Continue watching".
 * Only titles, the app's own thumbnails and the item number go there: no addresses, logins or adult content.
 */
@RequiresApi(26)
class Launcher(private val app: App) {
    private class Row(val id: String, val title: String, val items: List<Item>, val note: (Item) -> String)

    /** Call off the main thread. Writes nothing when nothing has changed. */
    @Synchronized fun update() {
        val s = app.settings
        // Regardless of settings: everyone at home can see the home screen.
        val q = Query(Query.ANY, Query.ALL, s.regions, s.minQuality, s.sort, false)
        val recent = app.db.itemsInOrder(app.db.ids(Query(Query.ANY, Query.RECENT, emptySet(), 0, 0, false), Home.ROW).toList())
        val today = app.db.itemsInOrder(listOf(Kind.MOVIE, Kind.SERIES).mapNotNull { Home.today(app.db, s, q, it) })
        val picks = app.db.itemsInOrder(app.db.recommendedIds(q, today.map { it.id }, Home.ROW))
        val rows = listOf(
            Row("recent", tr(R.string.recently_played), recent) { i -> if (i.kind == Kind.LIVE) tr(R.string.live) else if (Seek.canResume(i.pos, i.dur)) tr(R.string.resume_from, Seek.time(i.pos)) else pl.szybkatv.core.EpisodeText.shown(i.episode) },
            Row("today", tr(R.string.for_today), today) { i -> if (i.kind == Kind.MOVIE) tr(R.string.movie_for_today) else tr(R.string.series_for_today) },
            Row("picks", tr(R.string.recommended), picks) { i -> if (i.year > 0) "${i.year}" else "" },
        )
        // The number at the start goes up when the tile format changes, so that old ones get replaced.
        val sign = hash("3|" + rows.joinToString("|") { r -> r.id + r.title + r.items.joinToString(",") { "${it.id}:${it.name}:${r.note(it)}" } })
        if (sign == s.launcherSign) return
        val used = HashSet<String>()
        missing = false
        for (r in rows) {
            val channel = channel(r.id, r.title) ?: return
            app.contentResolver.delete(TvContract.buildPreviewProgramsUriForChannel(channel), null, null)
            r.items.forEachIndexed { n, i ->
                val v = program(i, r.note(i), used)
                v.put(TvContract.PreviewPrograms.COLUMN_CHANNEL_ID, channel)
                v.put(TvContract.PreviewPrograms.COLUMN_WEIGHT, r.items.size - n)
                app.contentResolver.insert(TvContract.PreviewPrograms.CONTENT_URI, v)
            }
        }
        watchNext(recent.filter { it.kind != Kind.LIVE && Seek.canResume(it.pos, it.dur) }, used)
        dir(app).listFiles().orEmpty().filter { it.name !in used }.forEach { it.delete() }
        // Without Surfshark some thumbnails cannot be made, so the next run tries again.
        s.launcherSign = if (missing) "" else sign
        Log.i("SzybkaTV", "Rzędy launchera: " + rows.joinToString { "${it.title} ${it.items.size}" })
    }

    private var missing = false

    private fun channel(id: String, title: String): Long? {
        val cr = app.contentResolver
        val v = ContentValues().apply {
            put(TvContract.Channels.COLUMN_TYPE, TvContract.Channels.TYPE_PREVIEW)
            put(TvContract.Channels.COLUMN_DISPLAY_NAME, title)
            put(TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID, id)
            put(TvContract.Channels.COLUMN_APP_LINK_INTENT_URI, Intent(app, MainActivity::class.java).toUri(Intent.URI_INTENT_SCHEME))
        }
        cr.query(TvContract.Channels.CONTENT_URI, arrayOf(TvContract.Channels._ID, TvContract.Channels.COLUMN_INTERNAL_PROVIDER_ID), null, null, null)?.use { c ->
            while (c.moveToNext()) if (c.getString(1) == id) return c.getLong(0).also { cr.update(TvContract.buildChannelUri(it), v, null, null) }
        }
        val new = ContentUris.parseId(cr.insert(TvContract.Channels.CONTENT_URI, v) ?: return null)
        cr.openOutputStream(TvContract.buildChannelLogoUri(new))?.use { out ->
            val logo = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888)
            app.packageManager.getApplicationIcon(app.packageName).run { setBounds(0, 0, 160, 160); draw(Canvas(logo)) }
            logo.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        TvContract.requestChannelBrowsable(app, new)
        return new
    }

    /** Fields shared by rows and "Continue watching"; both tables name them the same. */
    private fun program(i: Item, note: String, used: MutableSet<String>, resume: Boolean = false) = ContentValues().apply {
        put(TvContract.PreviewPrograms.COLUMN_TYPE, when (i.kind) {
            Kind.LIVE -> TvContract.PreviewPrograms.TYPE_CHANNEL; Kind.MOVIE -> TvContract.PreviewPrograms.TYPE_MOVIE; else -> TvContract.PreviewPrograms.TYPE_TV_SERIES })
        put(TvContract.PreviewPrograms.COLUMN_TITLE, i.name)
        put(TvContract.PreviewPrograms.COLUMN_SHORT_DESCRIPTION, note)
        put(TvContract.PreviewPrograms.COLUMN_INTERNAL_PROVIDER_ID, hash(i.key))
        put(TvContract.PreviewPrograms.COLUMN_POSTER_ART_ASPECT_RATIO, TvContract.PreviewPrograms.ASPECT_RATIO_16_9)
        put(TvContract.PreviewPrograms.COLUMN_INTENT_URI, Intent(app, MainActivity::class.java).putExtra(OPEN, i.id).putExtra(RESUME, resume).toUri(Intent.URI_INTENT_SCHEME))
        val name = hash("${i.kind}:${i.year}:${i.name}:${i.logo}") + ".jpg"
        val file = File(dir(app).apply { mkdirs() }, name)
        if (file.exists() || app.images.still(i, file)) {
            used += name
            put(TvContract.PreviewPrograms.COLUMN_POSTER_ART_URI, "content://$AUTHORITY/$name")
        } else missing = true
    }

    private fun watchNext(items: List<Item>, used: MutableSet<String>) {
        val cr = app.contentResolver
        val uri = TvContract.WatchNextPrograms.CONTENT_URI
        // Whatever someone removed from this row in the launcher comes back only after being watched again.
        val removed = HashMap<String, Long>()
        cr.query(uri, arrayOf(TvContract.WatchNextPrograms._ID, TvContract.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID,
            TvContract.WatchNextPrograms.COLUMN_BROWSABLE, TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS), null, null, null)?.use { c ->
            while (c.moveToNext()) if (c.getInt(2) == 0) removed[c.getString(1).orEmpty()] = c.getLong(3)
                else cr.delete(TvContract.buildWatchNextProgramUri(c.getLong(0)), null, null)
        }
        for (i in items) {
            val played = app.db.played(i.key)
            if (played <= (removed[hash(i.key)] ?: -1)) continue
            val v = program(i, listOf(pl.szybkatv.core.EpisodeText.shown(i.episode), tr(R.string.resume_from, Seek.time(i.pos))).filter { it.isNotEmpty() }.joinToString("  ·  "), used, resume = true)
            v.put(TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE, TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
            v.put(TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, played)
            v.put(TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, i.pos.toInt())
            v.put(TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS, i.dur.toInt())
            cr.insert(uri, v)
        }
    }

    companion object {
        const val AUTHORITY = "pl.szybkatv.posters"
        /** Item number in the intent from the launcher. */
        const val OPEN = "open"
        /** A "Continue watching" tile: plays from where it stopped, without asking. */
        const val RESUME = "resume"
        fun dir(c: android.content.Context) = File(c.cacheDir, "launcher")
        fun hash(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }
        fun supported(app: App) = Build.VERSION.SDK_INT >= 26 && app.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
    }
}

/** Gives the launcher thumbnails and nothing else: read only, and only files with a name that [Launcher] assigns itself. */
class Posters : ContentProvider() {
    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val name = name(uri.path.orEmpty()) ?: throw java.io.FileNotFoundException()
        if (mode != "r") throw SecurityException(tr(R.string.read_only))
        return ParcelFileDescriptor.open(File(Launcher.dir(context!!), name), ParcelFileDescriptor.MODE_READ_ONLY)
    }
    override fun onCreate() = true
    override fun getType(uri: Uri) = if (name(uri.path.orEmpty()) != null) "image/jpeg" else null
    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun insert(u: Uri, v: ContentValues?) = null
    override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
    override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0

    companion object {
        private val NAME = Regex("/([0-9a-f]{40}\\.jpg)")
        fun name(path: String): String? = NAME.matchEntire(path)?.groupValues?.get(1)
    }
}
