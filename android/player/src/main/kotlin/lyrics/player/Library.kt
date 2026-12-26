package lyrics.player

import android.content.ContentUris
import android.content.Context
import android.provider.MediaStore

/**
 * What is on the phone.
 *
 * One `MediaStore.Audio` scan rather than a walk of the filesystem: the store
 * already knows the tags, the durations and the album ids, it is kept up to
 * date by the system, and reading it needs no storage permission for the
 * columns wanted here.
 */
data class Track(
    val id: Long,
    val uri: String,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val length: Double,
    val year: Int,
    /** The track's number on its disc (1-based; 0 when the file has none). */
    val trackNo: Int,
    /** Which disc of a set it is on (0 when the file does not say). */
    val disc: Int = 0,
    /** Where its file is, or "" for a song that is no file here. */
    val path: String = "",
) {
    /** Where it comes on its album: disc by disc, then by number. */
    val place: Int get() = disc.coerceAtLeast(1) * 1000 + trackNo
}

class Library(private val context: Context) {

    private val prefs = context.getSharedPreferences("mild-library", Context.MODE_PRIVATE)

    /**
     * The one folder the library is read from, as a path inside its volume
     * ("Music/Albums/"), or "" for every song on the phone.
     */
    var folder: String
        get() = prefs.getString("folder", "").orEmpty()
        set(v) { prefs.edit().putString("folder", v).apply() }

    /** Every song the store knows about, longest field first. */
    fun tracks(): List<Track> {
        val cols = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.TRACK,
            @Suppress("DEPRECATION") MediaStore.Audio.Media.DATA,
        )
        val out = mutableListOf<Track>()
        // IS_MUSIC keeps ringtones, notifications and podcasts out of a
        // library that is meant to be songs.
        val dir = folder.trim().trim('/')
        // Inside the chosen folder, and anything below it.
        val inFolder = when {
            dir.isEmpty() -> ""
            android.os.Build.VERSION.SDK_INT >= 29 -> " AND ${MediaStore.Audio.Media.RELATIVE_PATH} LIKE ?"
            else -> @Suppress("DEPRECATION") " AND ${MediaStore.Audio.Media.DATA} LIKE ?"
        }
        val args = when {
            dir.isEmpty() -> null
            android.os.Build.VERSION.SDK_INT >= 29 -> arrayOf("$dir/%")
            else -> arrayOf("%/$dir/%")
        }
        val where = "${MediaStore.Audio.Media.IS_MUSIC} != 0$inFolder"
        val order = "${MediaStore.Audio.Media.ARTIST} ASC, " +
            "${MediaStore.Audio.Media.ALBUM} ASC, ${MediaStore.Audio.Media.TRACK} ASC"
        runCatching {
            context.contentResolver.query(
                MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, cols, where, args, order
            )?.use { c ->
                val id = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
                val ti = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
                val ar = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
                val al = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
                val ai = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
                val du = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
                val yr = c.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
                val tn = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
                @Suppress("DEPRECATION") val pa = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATA)
                while (c.moveToNext()) {
                    val rowId = c.getLong(id)
                    out.add(Track(
                        id = rowId,
                        uri = ContentUris.withAppendedId(
                            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, rowId).toString(),
                        title = c.getString(ti) ?: "",
                        artist = c.getString(ar) ?: "",
                        album = c.getString(al) ?: "",
                        albumId = c.getLong(ai),
                        length = c.getLong(du) / 1000.0,
                        year = c.getInt(yr),
                        // The store packs a disc number into the thousands.
                        trackNo = c.getInt(tn) % 1000,
                        disc = c.getInt(tn) / 1000,
                        path = c.getString(pa) ?: "",
                    ))
                }
            }
        }
        return Beside.named(context, out)
    }

    /** Where the cover for an album lives. */
    fun artUri(albumId: Long): String =
        ContentUris.withAppendedId(
            android.net.Uri.parse("content://media/external/audio/albumart"),
            albumId).toString()

    /**
     * Genres, each with the ids of the tracks in it. A join away from the
     * tracks table, and what most phones' music is actually sorted by.
     */
    fun genres(): List<Shelf> = shelves(
        MediaStore.Audio.Genres.EXTERNAL_CONTENT_URI,
        MediaStore.Audio.Genres._ID, MediaStore.Audio.Genres.NAME,
    ) { id -> MediaStore.Audio.Genres.Members.getContentUri("external", id) }

    /** The phone's own playlists, in their own order. */
    @Suppress("DEPRECATION")
    fun playlists(): List<Shelf> = shelves(
        MediaStore.Audio.Playlists.EXTERNAL_CONTENT_URI,
        MediaStore.Audio.Playlists._ID, MediaStore.Audio.Playlists.NAME,
        order = MediaStore.Audio.Playlists.Members.PLAY_ORDER,
    ) { id -> MediaStore.Audio.Playlists.Members.getContentUri("external", id) }

    @Suppress("DEPRECATION")
    private fun shelves(table: android.net.Uri, idCol: String, nameCol: String,
                        order: String? = null, members: (Long) -> android.net.Uri): List<Shelf> {
        val out = mutableListOf<Shelf>()
        runCatching {
            context.contentResolver.query(table, arrayOf(idCol, nameCol), null, null, "$nameCol ASC")?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val name = c.getString(1)?.trim().orEmpty()
                    if (name.isEmpty()) continue
                    val ids = mutableListOf<Long>()
                    runCatching {
                        context.contentResolver.query(members(id),
                            arrayOf(MediaStore.Audio.Playlists.Members.AUDIO_ID), null, null, order)?.use { m ->
                            while (m.moveToNext()) ids.add(m.getLong(0))
                        }
                    }
                    if (ids.isNotEmpty()) out.add(Shelf(id, name, ids))
                }
            }
        }
        return out
    }
}

/** A named list of track ids: a genre, or a playlist. */
data class Shelf(val id: Long, val name: String, val trackIds: List<Long>)

/** An album, gathered from the tracks that name it. */
data class Album(val id: Long, val title: String, val artist: String, val year: Int, val tracks: List<Track>)

/** Albums out of a track list, in the order the list has them. */
fun albumsOf(tracks: List<Track>): List<Album> =
    tracks.groupBy { it.albumId }.map { (id, ts) ->
        val sorted = ts.sortedBy { it.place }
        val artists = ts.map { it.artist }.distinct()
        Album(id, ts.first().album, if (artists.size == 1) artists[0] else "Various artists",
              ts.maxOf { it.year }, sorted)
    }.sortedWith(compareBy({ it.artist.lowercase() }, { it.title.lowercase() }))

private val ARTIST_SPLIT = Regex("\\s*(?:,|&| feat\\.? | ft\\.? | x | with )\\s*", RegexOption.IGNORE_CASE)

/**
 * The artists a credit names, the lead first: "A feat. B", "A, B", "A & B",
 * "A x B" and "A with B" are each A and B. Never empty: a blank credit is
 * "Unknown artist".
 */
fun artistNames(credit: String): List<String> =
    credit.split(ARTIST_SPLIT).map { it.trim() }.filter { it.isNotEmpty() }.distinctBy { it.lowercase() }
        .ifEmpty { listOf("Unknown artist") }

/** The songs of [tracks] that credit [name], lead or featured. */
fun songsBy(tracks: List<Track>, name: String): List<Track> {
    val n = name.trim().lowercase()
    return tracks.filter { t -> artistNames(t.artist).any { it.lowercase() == n } }
}

/**
 * Artists out of a track list, each with their tracks: a song counts under
 * every artist its credit names, so "A feat. B" is A's and B's. Names are
 * matched whatever their case, and shown as most of the songs spell them.
 */
fun artistsOf(tracks: List<Track>): List<Pair<String, List<Track>>> {
    val songs = LinkedHashMap<String, MutableList<Track>>()
    val spelt = HashMap<String, MutableMap<String, Int>>()
    for (t in tracks) for (a in artistNames(t.artist)) {
        val k = a.lowercase()
        songs.getOrPut(k) { mutableListOf() }.add(t)
        spelt.getOrPut(k) { HashMap() }.merge(a, 1, Int::plus)
    }
    return songs.map { (k, ts) -> spelt.getValue(k).maxByOrNull { it.value }!!.key to ts as List<Track> }
        .sortedBy { it.first.lowercase() }
}
