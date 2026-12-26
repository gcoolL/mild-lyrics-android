package lyrics.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import lyrics.player.Track

/**
 * Home: what was played last, the chart,
 * Spotify's own shelves where the reader is logged in, and the songs that
 * already have word-by-word lyrics here.
 */
@UnstableApi
@Composable
fun HomeTab(queue: Queue, kinds: Kinds, likes: Likes, nav: Nav, nowTitle: String, nowArtist: String, canRead: Boolean, canFollow: Boolean,
            onAllowLibrary: () -> Unit, onAllowFollow: () -> Unit, bottom: androidx.compose.ui.unit.Dp) {
    @Suppress("UNUSED_EXPRESSION") queue.scanned
    val ctx = LocalContext.current
    val station = queue.stationRef
    val tracks = queue.tracks
    val chart by produceState<List<SpTrack>?>(null) { value = withContext(Dispatchers.IO) { SpotifyLib.tracks(ctx, SpotifyLib.GLOBAL_TOP, 50) } }
    // Read again on every settings change: the login happens in its own
    // screen, and a value read once kept the shelves away until a restart.
    val spLogin = remember { lyrics.viewer.Settings(ctx) }.let { it.changed; SpotifyLib.loggedIn(ctx) }
    val spShelves by produceState<List<SpShelf>?>(null, spLogin) {
        value = if (!SpotifyLib.loggedIn(ctx)) null else withContext(Dispatchers.IO) { SpotifyLib.home(ctx) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom = bottom)) {
        PageTitle("Home")
        if (!canFollow) Box(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp)) {
            AskCard("Follow your players", "Android tells an app what's playing only with notification access. " +
                    "Nothing is read from the notifications themselves.", "Allow", onAllowFollow)
        }
        if (!canRead) Box(Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp)) {
            AskCard("Music on this phone", "Suggestions, your history and the library come from the songs on this phone.",
                    "Allow", onAllowLibrary)
        }

        // With no connection: what is here, and nothing asked.
        if (Offline.now) { OfflineHome(queue, likes, nav, remember { lyrics.viewer.Settings(ctx) }); Spacer(Modifier.height(24.dp)); return@Column }

        // Made from your listening, three ways -- from the catalogue, never
        // the phone's own files (the desktop's `build_recs`). All three are
        // asked for together, so switching between them is instant.
        val heardLog = remember { Heard.get(ctx) }
        var mode by rememberSaveable { mutableStateOf("history") }
        // "This song" is kept per song; the other two are the reader's own.
        fun slot(m: String) = if (m == "song") "song:${nowTitle.lowercase()}|${nowArtist.lowercase()}" else m
        // Last time's picks, at once: a start (or a return after Android let the
        // app go) showed "Looking for songs…" and then pushed every shelf below
        // down when the answer came. Asked again behind them, and swapped in
        // only where something changed.
        val made = remember { mutableStateMapOf<String, Pair<List<Recs.Pick>, String>>().apply { putAll(HomeKept.load(ctx)) } }
        val set = remember { lyrics.viewer.Settings(ctx) }
        LaunchedEffect(nowTitle, nowArtist, heardLog.version / 5) {
            // The song is often read a moment after the screen is up: one ask, not two.
            kotlinx.coroutines.delay(400)
            val fallback = Suggest.top(station, 20).map { it.first.artist }.distinct()
            for (m in listOf(mode) + listOf("history", "song", "fresh").filter { it != mode }) {
                if (m == "song" && nowTitle.isBlank()) continue
                val got = withContext(Dispatchers.IO) {
                    runCatching {
                        Recs.forMode(m, heardLog, fallback, nowTitle, nowArtist, set.dropSkips,
                                     if (set.preferWbw) { t, a -> kinds.ofNames(t, a).let { it == "line" || it == "static" } } else null)
                    }.getOrNull()
                } ?: continue
                val k = slot(m)
                // An empty answer (the catalogue not answering) keeps what is shown.
                if (got.first.isEmpty() && !made[k]?.first.isNullOrEmpty()) continue
                if (made[k] != got) made[k] = got
                HomeKept.save(ctx, k, got)
            }
        }
        // On its side: four covers across, not two each taller than the
        // screen, and the switch beside its title.
        val side = sideways()
        val card = if (isTv()) tvCard() else 140.dp
        Column(Modifier.padding(start = 20.dp, end = 20.dp, top = if (side) 0.dp else 20.dp)) {
            val got = made[slot(mode)]
            val head: @Composable () -> Unit = {
                ShelfTitle(when (mode) { "song" -> "Like this song"; "fresh" -> "Something new"; else -> "Made from your listening" })
                if (!got?.second.isNullOrEmpty()) Text(got!!.second, color = Mild.t(0.55f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium,
                                                       maxLines = if (side) 1 else Int.MAX_VALUE, overflow = TextOverflow.Ellipsis)
            }
            val switch: @Composable (Modifier) -> Unit = { m ->
                Seg(listOf("history" to "Your listening", "song" to "This song", "fresh" to "Something new"), mode, m) { mode = it }
            }
            if (side) Row(Modifier.padding(bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f).padding(end = 16.dp)) { head() }
                switch(Modifier)
            } else { head(); switch(Modifier.padding(top = 12.dp, bottom = 16.dp)) }
            val picks = got?.first.orEmpty().take(4)
            when {
                mode == "song" && nowTitle.isBlank() -> Text("Play something and this fills with songs near it.", color = Mild.t(0.55f), fontSize = 13.5.sp)
                got == null -> Text("Looking for songs…", color = Mild.t(0.55f), fontSize = 13.5.sp)
                picks.isEmpty() -> Text("Play a few songs and this fills in from what you listen to.", color = Mild.t(0.55f), fontSize = 13.5.sp)
            }
            val list = picks.map { it.track }
            for ((row, pair) in picks.withIndex().chunked(if (side) 4 else 2).withIndex()) {
                Row(Modifier.padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    for ((i, p) in pair) key(p.track.title + p.track.artist) {
                        val q by produceState<String?>(null, p.track.title) {
                            value = withContext(KindLane) { kinds.ofNames(p.track.title, p.track.artist) }
                        }
                        Tile(queue, null, p.track.album, p.track.title, p.track.artist, p.why,
                             badge = if (q == "syllable") "Word-by-word" else "", artUrl = p.track.art,
                             modifier = Modifier.weight(1f)) { nav.playSpotify(list, i) }
                    }
                    repeat((if (side) 4 else 2) - pair.size) { Spacer(Modifier.weight(1f)) }
                }
                @Suppress("UNUSED_EXPRESSION") row
            }
        }

        // From every player followed, as the desktop's is; this phone's own
        // plays where nothing has been heard elsewhere yet.
        val heard = remember { Heard.get(ctx) }
        val across = if (side) 5 else 3
        val recent = remember(queue.version, tracks.size, heard.version, across) {
            heard.recent(across).map { it.asSp() }.ifEmpty {
                Suggest.recent(station, across).map { SpTrack("", it.title, it.artist, it.album, "", it.length) }
            }
        }
        if (recent.isNotEmpty()) Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 20.dp)) {
            ShelfHead("Recently played") { nav.libTab = "Songs"; nav.tab = Tab.LIBRARY }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                recent.forEachIndexed { i, t ->
                    val local = remember(t, tracks.size) { queue.localNamed(t.title, t.artist) }
                    Tile(queue, local, t.album, t.title, t.artist, titleSize = 14.5.sp, artUrl = t.art,
                         modifier = Modifier.weight(1f)) { nav.playSpotify(recent, i) }
                }
                repeat(across - recent.size) { Spacer(Modifier.weight(1f)) }
            }
        }

        // The play log's own shelves (the desktop's rediscover): what was
        // played around this date before, and songs played a lot and then not.
        val homeSet = remember { lyrics.viewer.Settings(ctx) }
        val logShelves = remember(heard.version, homeSet.shelfThen, homeSet.shelfFaded) {
            buildList {
                if (homeSet.shelfThen) heard.onThisDay().let { (ago, then) ->
                    if (then.isNotEmpty()) add(Triple("On this day", "What you played around this date $ago", then))
                }
                if (homeSet.shelfFaded) heard.faded().takeIf { it.size >= 3 }?.let {
                    add(Triple("Rediscover", "Played a lot, then not for two months", it))
                }
            }
        }
        // Coming soon: announced releases by the artists played most, with a countdown.
        val soon by produceState(emptyList<Upcoming.Release>(), homeSet.shelfSoon) {
            if (!homeSet.shelfSoon) { value = emptyList(); return@produceState }
            value = withContext(Dispatchers.IO) {
                runCatching { Upcoming.soon(ctx, heard.topArtists(40, 90).map { it.first }) }.getOrDefault(emptyList())
            }
        }
        if (soon.isNotEmpty()) Column(Modifier.padding(top = 32.dp)) {
            ShelfTitle("Coming soon", Modifier.padding(start = 20.dp, end = 20.dp))
            Text("From artists you play", color = Mild.t(0.55f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium,
                 modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp))
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                for (r in soon.take(12)) Column(Modifier.width(card).clip(RoundedCornerShape(10.dp)).clickable {
                    if (r.url.isNotEmpty()) runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse(r.url)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }) {
                    Art(r.art.ifEmpty { null }, r.art.ifEmpty { null }, 320, r.title, Modifier.size(card), radius = 8.dp)
                    Text(r.title, color = Mild.t, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                         overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                    Text(r.artist, color = Mild.t(0.55f), fontSize = 12.5.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Countdown(r.at)
                }
            }
        }
        for ((title, note, list) in logShelves) Column(Modifier.padding(top = 32.dp)) {
            ShelfTitle(title, Modifier.padding(start = 20.dp, end = 20.dp))
            Text(note, color = Mild.t(0.55f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium,
                 modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp))
            val sp = remember(list) { list.map { it.asSp() } }
            Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                sp.forEachIndexed { i, t ->
                    val local = remember(t, tracks.size) { queue.localNamed(t.title, t.artist) }
                    Tile(queue, local, t.album, t.title, t.artist, titleSize = 14.sp, artUrl = t.art,
                         modifier = Modifier.width(if (isTv()) card else 130.dp)) { nav.playSpotify(sp, i) }
                }
            }
        }

        // The chart: Spotify's Top 50 where it answers, the reader's own most
        // played where it does not.
        val sp = chart
        if (!sp.isNullOrEmpty()) Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 32.dp)) {
            ShelfHead("Top songs", "Spotify · Global") { nav.open(LibPage.Spotify(SpotifyLib.GLOBAL_TOP, "Top 50", "Spotify · Global")) }
            Panel(Modifier.padding(top = 10.dp)) {
                Column(Modifier.padding(6.dp)) {
                    sp.take(5).forEachIndexed { i, t -> SpRow(t, kinds, lead = "${i + 1}") { nav.playSpotify(sp, i) } }
                }
            }
        } else {
            val top = remember(queue.version, tracks.size) { Suggest.top(station, 5) }
            if (top.isNotEmpty()) Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 32.dp)) {
                ShelfHead("Top songs", "Your most played · 30 days") { nav.open(LibPage.Stats) }
                Panel(Modifier.padding(top = 10.dp)) {
                    Column(Modifier.padding(6.dp)) {
                        top.forEachIndexed { i, (t, _) ->
                            SongRow(queue, t, kinds, null, onPlay = { queue.playList(top.map { it.first }, i) }, lead = "${i + 1}", nav = nav)
                        }
                    }
                }
            }
        }

        // Spotify's own suggestions, for the logged-in account.
        for (shelf in spShelves.orEmpty().take(3)) {
            Column(Modifier.padding(top = 32.dp)) {
                ShelfTitle(shelf.title, Modifier.padding(start = 20.dp, end = 20.dp, bottom = 10.dp))
                Row(Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 20.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    for (it in shelf.items.take(10)) Column(Modifier.width(card).clip(RoundedCornerShape(10.dp))
                        .clickable { nav.open(LibPage.Spotify(it.uri, it.name, it.sub)) }) {
                        Art(it.art.ifEmpty { null }, it.art.ifEmpty { null }, 320, it.name, Modifier.size(card), radius = 8.dp)
                        Text(it.name, color = Mild.t, fontSize = 14.5.sp, fontWeight = FontWeight.Bold, maxLines = 1,
                             overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 8.dp))
                        if (it.sub.isNotEmpty()) Text(it.sub, color = Mild.t(0.55f), fontSize = 12.5.sp, maxLines = 2,
                             overflow = TextOverflow.Ellipsis, lineHeight = 16.sp)
                    }
                }
            }
        }

        val worded by produceState(emptyList<Track>(), tracks.size) {
            value = withContext(Dispatchers.IO) {
                val out = mutableListOf<Track>()
                for (t in tracks) { if (kinds.of(t) == "syllable") out.add(t); if (out.size >= 5) break }
                out
            }
        }
        if (worded.isNotEmpty()) Column(Modifier.padding(start = 20.dp, end = 20.dp, top = 32.dp)) {
            ShelfTitle("Word-by-word in your library")
            Text("Saved TTMLs", color = Mild.t(0.55f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium,
                 modifier = Modifier.padding(bottom = 10.dp))
            Panel {
                Column(Modifier.padding(6.dp)) {
                    worded.forEachIndexed { i, t ->
                        SongRow(queue, t, null, null, onPlay = { queue.playList(worded, i) },
                                tag = if (t.length > 0) mmss(t.length) else "", nav = nav)
                    }
                }
            }
        }
        if (tracks.isEmpty() && sp.isNullOrEmpty() && spShelves.isNullOrEmpty() && canRead && queue.libraryReady) Text(
            "Nothing on this phone that Android calls music yet. Play something in any app and the words follow it.",
            color = Mild.t(0.62f), fontSize = 15.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp))
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun ShelfHead(title: String, note: String = "", seeAll: () -> Unit) {
    Column(Modifier.padding(bottom = if (note.isEmpty()) 10.dp else 0.dp)) {
        Row(verticalAlignment = Alignment.Bottom) {
            ShelfTitle(title, Modifier.weight(1f))
            Text("See all", color = Mild.t(0.62f), fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold,
                 modifier = Modifier.clip(RoundedCornerShape(6.dp)).clickable(onClick = seeAll).padding(4.dp))
        }
        if (note.isNotEmpty()) Text(note, color = Mild.t(0.55f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium)
    }
}

/** A release's countdown, ticking on its own so nothing else redraws with it. */
@Composable
private fun Countdown(at: Long) {
    val now by produceState(System.currentTimeMillis(), at) {
        while (true) { kotlinx.coroutines.delay(1000); value = System.currentTimeMillis() }
    }
    Text(Upcoming.countdown(at, now), color = Mild.PINK, fontSize = 12.5.sp, fontWeight = FontWeight.Bold)
}


/**
 * The "Made from your listening" picks as last shown, on disk: one per mode,
 * and "This song" for the last song only.
 */
private object HomeKept {
    private fun prefs(ctx: android.content.Context) = ctx.getSharedPreferences("mild-home", android.content.Context.MODE_PRIVATE)

    fun load(ctx: android.content.Context): Map<String, Pair<List<Recs.Pick>, String>> = runCatching {
        val o = org.json.JSONObject(prefs(ctx).getString("made", "{}")!!)
        o.keys().asSequence().associateWith { k ->
            val e = o.getJSONObject(k)
            val a = e.getJSONArray("p")
            (0 until a.length()).map { i ->
                val t = a.getJSONObject(i)
                Recs.Pick(SpTrack(t.optString("u"), t.optString("t"), t.optString("a"), t.optString("l"),
                                  t.optString("art"), t.optDouble("len", 0.0)), t.optString("w"))
            } to e.optString("s")
        }
    }.getOrDefault(emptyMap())

    @Synchronized
    fun save(ctx: android.content.Context, key: String, got: Pair<List<Recs.Pick>, String>) {
        runCatching {
            val o = org.json.JSONObject(prefs(ctx).getString("made", "{}")!!)
            // One song's "This song" at a time.
            if (key.startsWith("song:")) o.keys().asSequence().toList().filter { it.startsWith("song:") }.forEach { o.remove(it) }
            o.put(key, org.json.JSONObject().put("s", got.second).put("p", org.json.JSONArray(got.first.take(8).map { p ->
                org.json.JSONObject().put("u", p.track.uri).put("t", p.track.title).put("a", p.track.artist)
                    .put("l", p.track.album).put("art", p.track.art).put("len", p.track.length).put("w", p.why)
            })))
            prefs(ctx).edit().putString("made", o.toString()).apply()
        }
    }
}
