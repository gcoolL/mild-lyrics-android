package lyrics.clock

import kotlinx.serialization.json.*
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The rules that let a browser tab become a track, against the desktop.
 *
 * This is the case the whole feature exists for: Firefox playing YouTube Music
 * reports a page title, not a song, and what comes out the other side has to be
 * an artist and a title a lyric provider will recognise.
 */
class IdentityTest {

    @Test
    fun songFromVideoMatchesTheDesktop() {
        if (Goldens.skip("song_from_video.json")) return
        val rows = Goldens.load("song_from_video.json")
        val faults = mutableListOf<String>()
        for (row in rows) {
            val o = row.jsonObject
            val title = o["title"]!!.jsonPrimitive.content
            val artist = o["artist"]!!.jsonPrimitive.content
            val want = o["song"]!!.jsonArray.map { it.jsonPrimitive.content }
            val wantKey = o["key"]!!.jsonPrimitive.content
            val (t, a) = songFromVideo(title, artist)
            if (listOf(t, a) != want) {
                faults.add("\"$title\" / \"$artist\" -> wanted $want, got [$t, $a]")
            }
            val key = songKey(t, a)
            if (key != wantKey) faults.add("\"$title\": key wanted $wantKey, got $key")
        }
        println("  song_from_video: ${rows.size} title(s), ${faults.size} fault(s)")
        faults.forEach { println("    $it") }
        assertEquals(0, faults.size, "title cleaning disagrees with the desktop")
    }

    @Test
    fun songKeyMatchesTheDesktop() {
        if (Goldens.skip("song_key.json")) return
        val rows = Goldens.load("song_key.json")
        val faults = mutableListOf<String>()
        for (row in rows) {
            val o = row.jsonObject
            val got = songKey(o["title"]!!.jsonPrimitive.content,
                              o["artist"]!!.jsonPrimitive.content)
            val want = o["key"]!!.jsonPrimitive.content
            if (got != want) faults.add("${o["title"]} / ${o["artist"]}: wanted $want, got $got")
        }
        println("  song_key: ${rows.size} key(s), ${faults.size} fault(s)")
        faults.forEach { println("    $it") }
        assertEquals(0, faults.size, "song keys disagree with the desktop")
    }

    @Test
    fun looksLikeASongMatchesTheDesktop() {
        if (Goldens.skip("looks_like_a_song.json")) return
        val rows = Goldens.load("looks_like_a_song.json")
        val faults = mutableListOf<String>()
        for (row in rows) {
            val o = row.jsonObject
            val m = o["meta"]!!.jsonObject
            fun s(k: String) = (m[k] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: ""
            val meta = Meta(
                title = s("title"), artist = s("artist"), album = s("album"),
                url = s("url"), length = (m["length"] as? JsonPrimitive)?.doubleOrNull ?: 0.0,
            )
            val got = looksLikeASong(
                meta,
                who = o["who"]!!.jsonPrimitive.content,
                longest = o["longest"]!!.jsonPrimitive.double,
                kind = o["kind"]!!.jsonPrimitive.content,
            )
            val want = o["song"]!!.jsonPrimitive.boolean
            if (got != want) faults.add("${meta.title} (${o["who"]}): wanted $want, got $got")
        }
        println("  looks_like_a_song: ${rows.size} verdict(s), ${faults.size} fault(s)")
        faults.forEach { println("    $it") }
        assertEquals(0, faults.size, "the is-this-a-song rule disagrees with the desktop")
    }
}
