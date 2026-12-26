package lyrics.sources

import kotlinx.serialization.json.*
import lyrics.document.parseLrc

/** What is known about the song being asked after. */
data class Track(
    val title: String,
    val artist: String,
    val album: String = "",
    val length: Double = 0.0,
    /** Whether the player says this cut is explicit; null where it does not say. */
    val explicit: Boolean? = null,
)

const val LRCLIB_BASE = "https://lrclib.net"

/** How far a hit's duration may be from ours and still be this recording. */
private const val LRCLIB_NEAR = 4.0

/** Whether LRCLIB's word syncs are wanted: Settings, Sources, Syncs has its word entry on (always so on the simple list). */
private fun wordsWanted() = "lrclib@w" !in syncsOff

/**
 * LRCLIB, by exact record where it has one and by search where it does not.
 *
 * Ported from `from_lrclib` in `aligner/lyric_sources.py`: its word sync (the
 * record's Lyricsfile) when that is wanted, its LRC otherwise.
 *
 * `/api/get` matches the name, the byline and the duration itself, so what
 * comes back from it is this recording or nothing. `/api/search` matches on the
 * words, and until the cut test below the only thing asked of a hit was that it
 * be within four seconds -- which is how the search for Protostar's
 * instrumental "Galaxies" came back with "Galaxies (Rogue Remix)", four minutes
 * flat against four minutes five, sorted to the top for being the only hit
 * anybody had synced.
 */
fun fromLrclib(meta: Track, http: Http): JsonObject? {
    val title = meta.title.trim()
    val artist = meta.artist.trim()
    if (title.isEmpty() || artist.isEmpty()) return null

    val dur = meta.length
    val words = wordsWanted()
    var exact: ByteArray? = null
    if (dur > 0) {
        val q = qs("track_name" to title, "artist_name" to artist,
                   "album_name" to meta.album, "duration" to pyRound(dur))
        exact = http.get("$LRCLIB_BASE/api/get?$q", "application/json")
    }

    val rec: JsonObject
    if (exact == null) {
        val q = qs("track_name" to title, "artist_name" to artist)
        val blob = http.get("$LRCLIB_BASE/api/search?$q", "application/json")
        val hits = blob?.let {
            runCatching {
                Json.parseToJsonElement(it.decodeToString()).jsonArray
                    .filterIsInstance<JsonObject>()
            }.getOrNull()
        } ?: emptyList()

        var kept = hits.filter {
            !it.flagOf("instrumental") && sameCut(it.textOf("trackName"), title)
        }
        if (dur > 0) kept = kept.filter { Math.abs(it.numOf("duration") - dur) <= LRCLIB_NEAR }
        // A synced hit before a plain one, a worded one first where words are wanted; among equals, the nearest duration.
        kept = kept.sortedWith(
            compareBy({ if (it.textOf("syncedLyrics").isEmpty()) 1 else 0 },
                      { if (words && !(it.flagOf("hasWordSync") && it.textOf("lyricsfile").isNotEmpty())) 1 else 0 },
                      { Math.abs(it.numOf("duration") - dur) }))
        rec = kept.firstOrNull() ?: return null
    } else {
        rec = runCatching {
            Json.parseToJsonElement(exact.decodeToString()) as? JsonObject
        }.getOrNull() ?: return null
    }

    if (rec.flagOf("instrumental")) return null
    if (words) parseLyricsfile(rec.textOf("lyricsfile"))?.takeIf { quality(it) == "syllable" }?.let { return it }
    return parseLrc(rec.textOf("syncedLyrics"), rec.textOf("plainLyrics"))
}



