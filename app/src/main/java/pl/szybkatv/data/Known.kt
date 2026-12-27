package pl.szybkatv.data

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import pl.szybkatv.core.Hash
import pl.szybkatv.core.LongIndex
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File

/**
 * What is on a playlist, as numbers only: whether an item has changed can be told without reading it from the database.
 * [key] recognizes the item, [raw] is a hash of what the provider sent, [row] of what is stored and [text] of its search index.
 */
class Known(expected: Int = 1024) {
    var size = 0
        private set
    var key = LongArray(expected.coerceAtLeast(16)); private set
    var raw = LongArray(key.size); private set
    var row = LongArray(key.size); private set
    var text = LongArray(key.size); private set
    var id = LongArray(key.size); private set
    private val places = LongIndex(expected)

    /** The place of [key], -1 when it is not here. */
    fun find(key: Long) = places[key]

    /** The same address may stand on a playlist many times; the next ones get keys of their own, always in the same order. */
    fun free(key: Long): Long { var k = key; while (places[k] >= 0) k = Hash.mix(k + 1); return k }

    fun add(key: Long, raw: Long = 0, row: Long = 0, text: Long = 0, id: Long = 0): Int {
        if (size == this.key.size) { val n = size * 2; this.key = this.key.copyOf(n); this.raw = this.raw.copyOf(n); this.row = this.row.copyOf(n); this.text = this.text.copyOf(n); this.id = this.id.copyOf(n) }
        this.key[size] = key; this.raw[size] = raw; this.row[size] = row; this.text[size] = text; this.id[size] = id
        places[key] = size
        return size++
    }

    private fun write(o: DataOutputStream) { o.writeInt(size); for (a in listOf(key, raw, row, text, id)) for (n in 0 until size) o.writeLong(a[n]) }

    companion object {
        private const val FORMAT = 1

        private fun read(i: DataInputStream): Known {
            val n = i.readInt(); val all = List(5) { LongArray(n) { i.readLong() } }
            return Known(n).also { k -> for (x in 0 until n) k.add(all[0][x], all[1][x], all[2][x], all[3][x], all[4][x]) }
        }

        /** Notes from the refresh that ended at [at]; [rules] is the version of the app, because a new one may read names differently. Null when they are not about what the database holds. */
        fun load(file: File, at: Long, rules: Long): Pair<Known, Known>? = try {
            if (!file.exists() || at == 0L) null
            else DataInputStream(file.inputStream().buffered(1 shl 16)).use { i -> if (i.readInt() != FORMAT || i.readLong() != at || i.readLong() != rules) null else read(i) to read(i) }
        } catch (e: java.io.IOException) { null }

        fun save(file: File, at: Long, rules: Long, items: Known, episodes: Known) {
            file.parentFile?.mkdirs()
            DataOutputStream(file.outputStream().buffered(1 shl 16)).use { o -> o.writeInt(FORMAT); o.writeLong(at); o.writeLong(rules); items.write(o); episodes.write(o) }
        }

        /** The same from the database itself, without [raw]: after an update of the app or going back to an earlier version. */
        fun items(sql: SQLiteDatabase, source: Long): Known {
            val h = Hash()
            val cats = HashMap<Long, String>()
            sql.rawQuery("SELECT id,kind,raw FROM category WHERE source=$source", null).each { cats[it.getLong(0)] = "${it.getInt(1)}:${it.getString(2)}" }
            val out = Known()
            // In parts, because one answer would hold the whole playlist in memory.
            var from = 0L
            while (true) {
                var n = 0
                sql.rawQuery("SELECT i.id,i.kind,i.cat,i.name,i.norm,i.region,i.quality,i.year,i.rating,i.added,i.neweps,i.logo,i.url,i.ext,i.key,i.ua,i.ref,i.alt,i.epg,i.raw,i.tmdb,f.norm " +
                    "FROM item i LEFT JOIN fts f ON f.docid=i.id WHERE i.id>$from AND i.source=$source ORDER BY i.id LIMIT 2000", null).each { c ->
                    n++; from = c.getLong(0)
                    val r = StoredItem(c.getInt(1), cats[c.getLong(2)].orEmpty(), c.getString(3), c.getString(4), c.getString(5), c.getInt(6), c.getInt(7), c.getFloat(8), c.getLong(9), c.getInt(10) == 1,
                        c.getString(11), c.getString(12), c.getString(13), c.getString(14), c.getString(15), c.getString(16), c.getString(17), c.getString(18), c.getString(19), c.getInt(20), c.getString(21).orEmpty())
                    out.add(out.free(h.add(r.key).take()), 0, r.hash(h), h.add(r.index).take(), from)
                }
                if (n < 2000) return out
            }
        }

        fun episodes(sql: SQLiteDatabase, source: Long): Known {
            val h = Hash()
            val out = Known()
            var from = 0L
            while (true) {
                var n = 0
                sql.rawQuery("SELECT e.id,i.key,e.season,e.number,e.title,e.url,e.key,e.ua,e.ref FROM episode e LEFT JOIN item i ON i.id=e.show WHERE e.id>$from AND e.source=$source ORDER BY e.id LIMIT 2000", null).each { c ->
                    n++; from = c.getLong(0)
                    val r = StoredEpisode(0, c.getString(1).orEmpty(), c.getInt(2), c.getInt(3), c.getString(4), c.getString(5), c.getString(6), c.getString(7), c.getString(8))
                    out.add(out.free(h.add(r.key).take()), 0, r.hash(h), 0, from)
                }
                if (n < 2000) return out
            }
        }

        private inline fun Cursor.each(f: (Cursor) -> Unit) = use { while (it.moveToNext()) f(it) }
    }
}

/** An item as it is stored; [cat] is "kind:raw name" of its category and [index] the text for searching. */
class StoredItem(
    val kind: Int, val cat: String, val name: String, val norm: String, val region: String, val quality: Int, val year: Int, val rating: Float, val added: Long, val newEpisodes: Boolean,
    val logo: String, val url: String, val ext: String, val key: String, val ua: String, val ref: String, val alt: String, val epg: String, val raw: String, val tmdb: Int, val index: String,
) {
    fun hash(h: Hash) = h.add(kind).add(cat).add(name).add(norm).add(region).add(quality).add(year).add(rating.toRawBits()).add(added).add(if (newEpisodes) 1 else 0)
        .add(logo).add(url).add(ext).add(key).add(ua).add(ref).add(alt).add(epg).add(raw).add(tmdb).take()

    fun write(o: DataOutputStream) {
        o.writeInt(kind); o.writeInt(quality); o.writeInt(year); o.writeFloat(rating); o.writeLong(added); o.writeBoolean(newEpisodes); o.writeInt(tmdb)
        for (s in arrayOf(cat, name, norm, region, logo, url, ext, key, ua, ref, alt, epg, raw, index)) o.text(s)
    }

    companion object {
        fun read(i: DataInputStream): StoredItem {
            val kind = i.readInt(); val quality = i.readInt(); val year = i.readInt(); val rating = i.readFloat(); val added = i.readLong(); val fresh = i.readBoolean(); val tmdb = i.readInt()
            val t = Array(14) { i.text() }
            return StoredItem(kind, t[0], t[1], t[2], t[3], quality, year, rating, added, fresh, t[4], t[5], t[6], t[7], t[8], t[9], t[10], t[11], t[12], tmdb, t[13])
        }
    }
}

/** An episode as it is stored; [show] is the place of its series on the new playlist. */
class StoredEpisode(val show: Int, val showKey: String, val season: Int, val number: Int, val title: String, val url: String, val key: String, val ua: String, val ref: String) {
    fun hash(h: Hash) = h.add(showKey).add(season).add(number).add(title).add(url).add(key).add(ua).add(ref).take()
    fun write(o: DataOutputStream) { o.writeInt(show); o.writeInt(season); o.writeInt(number); for (s in arrayOf(showKey, title, url, key, ua, ref)) o.text(s) }

    companion object {
        fun read(i: DataInputStream): StoredEpisode { val show = i.readInt(); val season = i.readInt(); val number = i.readInt(); val t = Array(6) { i.text() }; return StoredEpisode(show, t[0], season, number, t[1], t[2], t[3], t[4], t[5]) }
    }
}

// The ready-made writeUTF stops at 64 KB, and some playlists carry whole pictures in the address.
private fun DataOutputStream.text(s: String) { val b = s.toByteArray(); writeInt(b.size); write(b) }
private fun DataInputStream.text(): String { val b = ByteArray(readInt()); readFully(b); return String(b) }
