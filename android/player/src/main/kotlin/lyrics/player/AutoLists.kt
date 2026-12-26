package lyrics.player

import lyrics.player.Autoplay.Cand

/**
 * The lists autoplay's run is made of, as the desktop's `auto_candidates`
 * gathers them: YouTube Music's song radio for each seed, Spotify's when it
 * answers, Deezer's artist radio for the first, fused by rank. Skips of a
 * list's songs past those heard through halve its weight and leave it out at
 * SRC_OUT; the left-out lists come back as spares only when the rest cannot
 * fill a run, so skipping never ends it.
 *
 * What keeps a run on its song (desktop 2026-12-05, 2026-12-17): a junk radio
 * is left out, the anchor's healthy one brings the songs its first rows' own
 * radios share, a small artist's radio rows outside its circle sink, and a
 * soundtrack or fan song brings its albums or its search. Blocking.
 */
class AutoLists(
    /** The songs the run is made from: the anchor first. */
    private val seeds: List<Seed>,
    private val tally: Map<String, IntArray>,
    private val spotify: ((String, String) -> List<Cand>?)?,
    private val drop: (Cand) -> Boolean = { false },
) {
    /** A song to make a run from; [yt] its video id where it streams from YouTube. */
    data class Seed(val title: String, val artist: String, val album: String = "", val yt: String = "")

    private val lists = mutableListOf<List<Cand>>()
    private val weights = mutableListOf<Double>()
    private val names = mutableListOf<String>()
    private val spare = mutableListOf<Triple<List<Cand>, Double, String>>()     // left out at SRC_OUT
    private var near: Set<String>? = null
    private var kidsOk = false

    /** What each list brought, -1 where it could not be asked: for the log. */
    val said = linkedMapOf<String, Int>()
    /** The junk radios left out. */
    val junk = mutableListOf<String>()
    /** What the anchor belongs to: a game, a film, or what a fan song is about. */
    val theme: Autoplay.Theme? = seeds.firstOrNull()?.let { Autoplay.themeOf(it.title, it.album) }

    private fun add(got: List<Cand>?, w0: Double, name: String, hop: Int = 1): Int? {
        said[name] = got?.size ?: -1
        var tracks = got ?: return null
        near?.let { near ->
            if ((name.startsWith("yt:") || name.startsWith("hood:")) && !name.endsWith("~far")) {
                add(tracks.filter { Autoplay.artistOf(it.artist) !in near }, w0 * Autoplay.FAR_W, "$name~far", hop)
                tracks = tracks.filter { Autoplay.artistOf(it.artist) in near }
            }
        }
        val net = Autoplay.srcNet(tally, name)
        val w = w0 * Math.pow(Autoplay.SRC_HALF, net.toDouble())
        tracks = tracks.filter { kidsOk || !it.child }.map { it.copy(hop = hop) }
        if (tracks.isEmpty()) return null
        if (net >= Autoplay.SRC_OUT) { spare.add(Triple(tracks, w, name)); return null }
        lists.add(tracks); weights.add(w); names.add(name)
        return lists.size - 1
    }

    /** Candidate songs, best first. */
    fun gather(): List<Cand> {
        val first = seeds.firstOrNull() ?: return emptyList()
        kidsOk = Autoplay.isKids(first.title, first.artist, first.album)
        val dz = AutoSources.dzArtist(first.title, first.artist)
        // A small artist: its YouTube radios' rows by anyone outside its circle go in a list
        // of their own at FAR_W, so songs like it lead and the padding comes last.
        if (dz != null && dz.fans in 1 until Autoplay.SMALL_FANS) {
            val radio = AutoSources.dzRadio(dz.id)
            val related = AutoSources.dzRelated(dz.id)
            near = when {
                related == null -> null
                radio != null || related.isNotEmpty() -> Autoplay.circle(dz.name, radio.orEmpty(), related.map { it.name })
                // Deezer has neither: YouTube Music's "Fans might also like".
                else -> AutoSources.ytRelated(dz.name)?.takeIf { it.isNotEmpty() }?.let { yr -> Autoplay.circle(dz.name, emptyList(), yr.map { it.first }) }
            }
        }

        var own: Int? = null            // where the anchor's YouTube Music radio is in lists
        var stoodIn = false             // it was junk: its video's stands in
        for ((n, t) in seeds.take(3).withIndex()) {
            val w = if (n == 0) 1.0 else 0.5            // the anchor leads; songs heard since widen it
            val hop = if (n == 0) 1 else 2
            var vid = t.yt.ifEmpty { AutoSources.ytSongOf(t.title, t.artist).orEmpty() }
            if (vid.isNotEmpty()) {
                var got = AutoSources.ytRadio(vid)
                if (got == null) said["yt:$vid"] = -1
                else if (Autoplay.junk(got, t.title, t.artist, t.album)) {
                    junk.add("yt:$vid"); got = null
                    if (n == 0) videoRadio(t, vid)?.let { (r, v) -> got = r; vid = v; stoodIn = true }
                }
                got?.let { r ->
                    val at = add(r.tracks, w, "yt:$vid", hop)
                    if (n == 0) { own = at; neighbours(r, vid) }
                }
            }
            spotify?.takeIf { n < 2 }?.let { ask ->
                add(runCatching { ask(t.title, t.artist) }.getOrNull(), w * Autoplay.SPOT_W, "sp:" + Autoplay.songKey(t.title, t.artist), hop)
            }
        }
        theme?.let { themed(it, first) }
        if (dz != null) {
            val r = AutoSources.dzRadio(dz.id)
            add(r, 0.5, "dz:${dz.id}")
            val o = own
            if (near == null && o != null && !stoodIn && r != null && Autoplay.stray(lists[o], r)) {
                weights[o] = minOf(weights[o], Autoplay.STRAY_W)        // its music video's radio stands in
                val mv = AutoSources.ytVideoOf(first.title, first.artist).orEmpty()
                if (mv.isNotEmpty() && "yt:$mv" != names[o]) add(AutoSources.ytRadio(mv)?.tracks, 1.0, "yt:$mv")
            }
            if (near != null || Autoplay.fuse(lists, weights, names).size < Autoplay.AHEAD) {
                // A small artist's always: its circle is what its radios lack. And with the anchor's
                // radio junk and no video standing in, they are what the run is made of.
                val w = if (near != null || (junk.isNotEmpty() && own == null)) 0.5 else 0.25
                val related = AutoSources.dzRelated(dz.id)
                for (ra in related.orEmpty().take(6)) add(AutoSources.dzTop(ra.id)?.take(4), w, "dz-top:${ra.id}")
                if (related != null && related.isEmpty()) ytTop(dz.name, w)
            }
        } else if (Autoplay.fuse(lists, weights, names).size < Autoplay.AHEAD) {
            // An artist Deezer does not know at all: YouTube Music's related artists instead.
            val who = first.artist.substringBefore(",").trim()
            if (who.isNotEmpty()) ytTop(who, if (junk.isNotEmpty() && own == null) 0.5 else 0.25)
        }
        val out = Autoplay.fuse(lists, weights, names, drop)
        if (spare.isEmpty() || out.size >= Autoplay.AHEAD) return out
        // Every list soured: their songs not yet played carry on after the live ones (desktop 2026-11-29).
        for ((l, w, n) in spare) { lists.add(l); weights.add(w); names.add(n); said["$n (spare)"] = l.size }
        return Autoplay.fuse(lists, weights, names, drop)
    }

    /** The radio of the song's official music video, standing in for a junk radio of its upload. */
    private fun videoRadio(t: Seed, vid: String): Pair<Autoplay.Radio, String>? {
        val mv = AutoSources.ytVideoOf(t.title, t.artist).orEmpty()
        if (mv.isEmpty() || mv == vid) return null
        val got = AutoSources.ytRadio(mv) ?: return null
        if (Autoplay.junk(got, t.title, t.artist, t.album)) { junk.add("yt:$mv"); return null }
        return got to mv
    }

    /** The songs the radios of the anchor radio's first rows share, as one list: the song's community leads. */
    private fun neighbours(radio: Autoplay.Radio, vid: String) {
        val got = radio.tracks.map { it.yt }.filter { it.isNotEmpty() }.take(Autoplay.HOOD_N)
            .mapNotNull { AutoSources.ytRadio(it) }.filter { !Autoplay.junk(it) }.map { it.tracks }
        if (got.size >= Autoplay.HOOD_MIN) add(Autoplay.hood(got, radio.tracks), Autoplay.HOOD_W, "hood:$vid")
    }

    /**
     * The theme's own list. A soundtrack: its albums on Deezer, the anchor's
     * own first, their songs taken in turn. A fan song or meme: YouTube
     * Music's Songs search ("Minecraft parody").
     */
    private fun themed(theme: Autoplay.Theme, anchor: Seed) {
        if (theme.kind != "soundtrack") {
            val q = "${theme.name} ${theme.kind}"
            add(AutoSources.ytSongs(q)?.filter { !Autoplay.offTheme(it, theme) }, Autoplay.FAN_W, "theme:$q")
            return
        }
        val own = Autoplay.norm(anchor.album)
        val score = "score" in own.split(' ')
        val albums = AutoSources.dzAlbums(theme.name)?.filter {
            Autoplay.namesTheme(it.name, "", theme.name) && it.count >= Autoplay.THEME_MIN_TRACKS &&
                (score || "score" !in it.name.lowercase())                      // a film's score is no songs
        } ?: return
        val reads = albums.sortedBy { Autoplay.norm(it.name) != own }.take(Autoplay.THEME_ALBUMS)
            .mapNotNull { AutoSources.dzAlbumSongs(it.id, it.name) }
        val rows = (0 until (reads.maxOfOrNull { it.size } ?: 0)).flatMap { i -> reads.mapNotNull { it.getOrNull(i) } }
        if (rows.isNotEmpty()) add(rows, Autoplay.THEME_W, "theme:" + theme.name)
    }

    /** The top songs of the artists YouTube Music relates to [name], four each. */
    private fun ytTop(name: String, w: Double) {
        for ((who, page) in AutoSources.ytRelated(name).orEmpty().take(Autoplay.YT_RELATED))
            add(AutoSources.ytTop(who, page)?.take(4), w, "yt-top:$who")
    }
}
