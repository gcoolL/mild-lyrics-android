package lyrics.app

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.serialization.json.*
import lyrics.clock.Reading
import lyrics.connect.Sealer
import lyrics.connect.WORKER
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Listen along -- the desktop's `listen_along.py`, speaking the same protocol
 * through the same `Listen` room on the Worker, so a phone can share with a
 * PC, follow one, or follow another phone.
 *
 * Only the sharer ever sends, and only when the song, the pause or the place
 * changes; listeners send nothing and keep in step against their own player.
 * The state is sealed under a key only the invite carries (`kind = listen`):
 * the Worker relays bytes it cannot read. The room's "you" gives each side
 * the server's clock, so a listener's expected place is `pos + (server now - at)`.
 *
 * The exception is a listener's song suggestions, which the sharer answers.
 *
 * Not here: voice chat. Not here yet: lock/new invite, and carrying a share
 * across a restart.
 */
class ListenAlong private constructor(context: Context) {
    private val app = context.applicationContext
    private val follow = Follow.get(app)
    private val main = Handler(Looper.getMainLooper())
    private val http: OkHttpClient = lyrics.sources.Net.client.newBuilder()
        .readTimeout(0, TimeUnit.SECONDS).callTimeout(0, TimeUnit.SECONDS)
        .pingInterval(PING_S, TimeUnit.SECONDS).build()

    /** The built-in player's queue, from the screen that owns it (for the listener's plays). */
    @Volatile var queue: Queue? = null
    /** Where the sharer's songs start here: the "Play songs in" setting. */
    @Volatile var playIn: () -> String = { "Auto" }

    /** What to do with a listener's suggested song: "off", "ask" or "add" (`home_guests`). */
    @Volatile var guests: () -> String = { "ask" }

    /** Bumped on every change the screens show. */
    var version by mutableIntStateOf(0); private set

    var role = ""; private set               // "", "host" or "hear"
    private var secret = ByteArray(0)
    private var sealer: Sealer? = null
    private var link: Link? = null
    private var offset = 0.0
    var heard = 0; private set
    /** (role it ended, why), shown until the next try. */
    var error = "" to ""; private set
    // sharing
    private var last: JsonObject? = null
    private var lastMono = 0.0
    private var seen: Pair<Pair<String, Boolean>, Int>? = null
    private var qSeen: Pair<List<List<String>>, Int>? = null
    private var qNow: List<List<String>> = emptyList()
    private var qSent: List<List<String>>? = null
    private var sentAt = 0.0
    private var strayed = 0
    // listening
    var want: JsonObject? = null; private set
    private var gotAt = 0.0
    private var asked: Asked? = null
    private val mine = HashMap<String, String>()
    private var seekAt = 0.0
    private var seeks = 0
    private val errs = ArrayDeque<Double>()
    private val leads = HashMap<Boolean, Double>()
    private var landing: Triple<Double, Boolean, Double>? = null
    private var fineLeft = 0
    private var toggleAt = 0.0
    private var hostGoneAt = 0.0
    private var goneWait = HOST_WAIT
    private var warned = ""
    private var actAfter = 0.0
    private var heldAt = 0.0
    private var endArmed = ""
    private var noWordBy = 0.0
    var started = 0L; private set
    // suggestions
    class Guest(val title: String, val artist: String, val length: Double)
    /** Sharing: the suggestion on screen, waiting for its answer. */
    var asking by mutableStateOf<Guest?>(null); private set
    private val suggs = ArrayDeque<Guest>()
    private val suggTimes = ArrayDeque<Double>()
    private var suggAt = -99.0
    /** Listening: the titles sent, not answered yet. */
    private val sent = ArrayDeque<String>()

    private class Asked(val tid: String, val at: Double, val ourTid: String, val here: Boolean)

    private val tick = object : Runnable {
        override fun run() {
            try { if (role == "host") hostTick() else if (role == "hear") hearTick() }
            catch (e: Exception) { Log.w(TAG, "tick: $e") }
            if (role.isNotEmpty()) main.postDelayed(this, TICK_MS)
        }
    }

    private fun mono() = SystemClock.elapsedRealtime() / 1000.0
    private fun wall() = System.currentTimeMillis() / 1000.0
    private fun serverNow() = wall() + offset
    private fun changed() { version++ }
    /** The state goes out again at the next tick. */
    internal fun resend() { last = null; changed() }

    // ---------------------------------------------------------------- what plays here

    /** The reading as it stands: the screen's where it follows, else the player's own. */
    private fun reading(): Reading? =
        if (follow.driven() || Floating.following()) follow.reading else runCatching { follow.nowPlaying.read() }.getOrNull()

    /** The song's place now, carried on from its reading. */
    private fun position(r: Reading?): Double {
        r ?: return 0.0
        if (follow.reading?.tid == r.tid && (follow.driven() || Floating.following())) return follow.clock.position()
        return r.pos + if (r.status == "Playing") max(0.0, System.nanoTime() / 1e9 - r.at) else 0.0
    }

    private fun spotifyOf(r: Reading?): String = r?.tid?.takeIf { spotifyId(it) } ?: ""

    // ---------------------------------------------------------------- actions

    /** What the menu row says. */
    fun said(): String = when (role) {
        "host" -> if (link?.up == true) "Sharing · $heard listening" else "Sharing · connecting"
        "hear" -> when {
            link?.up != true -> "Connecting"
            hostGoneAt > 0 -> "Waiting for the sharer"
            else -> want?.str("title")?.takeIf { it.isNotEmpty() }?.let { "With $it" } ?: "Listening along"
        }
        else -> if (error.first.isNotEmpty()) "Stopped · ${error.second}" else "Off"
    }

    /** The badge's words, or null to show none: sharing shows only once somebody listens. */
    fun badge(): String? = when {
        role == "host" && link?.up == true && heard > 0 -> "$heard listening along"
        role == "hear" -> if (link?.up != true || hostGoneAt > 0) "Listening along · waiting" else "Listening along"
        else -> null
    }

    /** Start sharing (or keep sharing); the invite to hand out. */
    fun share(): String {
        if (role != "host") {
            if (!Sends.server) return ""
            stop(quiet = true)
            secret = Sealer.random(32)
            val hostKey = Sealer.hex(Sealer.random(16))
            if (!connect(hostKey)) return ""
            role = "host"; last = null; seen = null; qSeen = null
            started = System.currentTimeMillis()
            main.removeCallbacks(tick); main.postDelayed(tick, TICK_MS)
            changed()
        }
        return inviteText(secret)
    }

    fun invite(): String = if (role.isEmpty()) "" else inviteText(secret)
    fun pageUrl(): String = if (role.isEmpty()) "" else "$WORKER/l#${codeOf(secret)}"

    /** Follow the share behind [text]; false (and said why) where it is no invite. */
    fun join(text: String): Boolean {
        val s = readInvite(text) ?: run { Pills.say("Not a listen-along invite"); return false }
        if (role == "host" && s.contentEquals(secret)) { Pills.say("That's your own invite"); return false }
        if (!Sends.server) { Sends.withServer { join(text) }; return false }
        stop(quiet = true)
        secret = s
        if (!connect("")) return false
        role = "hear"; want = null; mine.clear()
        hostGoneAt = 0.0; goneWait = HOST_WAIT; noWordBy = 0.0
        started = System.currentTimeMillis()
        actAfter = mono() + 10.0
        main.removeCallbacks(tick); main.postDelayed(tick, TICK_MS)
        Pills.say("Waiting for the sharer's song")
        changed()
        return true
    }

    fun stop(quiet: Boolean = false) {
        if (role == "host" && link?.up == true && heard > 0) send(buildJsonObject { put("end", true) })
        link?.close()
        link = null; role = ""; heard = 0; want = null; last = null
        suggs.clear(); suggTimes.clear(); asking = null; sent.clear()
        main.removeCallbacks(tick)
        if (!quiet) Pills.say("Listen along stopped")
        changed()
    }

    /**
     * While listening along, skips and picked songs are the sharer's: the first
     * is refused, the same again within SKIP_AGAIN stops listening and goes through.
     */
    fun holds(what: String): Boolean {
        if (role != "hear") return false
        val now = mono()
        if (now - heldAt < SKIP_AGAIN) { heldAt = 0.0; stop(); return false }
        heldAt = now
        Pills.say("${if (what == "play") "Pick it" else "Skip"} again to stop listening along", 4.0)
        return true
    }

    // ---------------------------------------------------------------- the room

    private fun connect(hostKey: String): Boolean {
        error = "" to ""
        val s = Sealer(secret, "listen")
        sealer = s
        val url = WORKER.replaceFirst("http", "ws") + "/listen/${s.room}?" +
            (if (hostKey.isNotEmpty()) "as=host&k=$hostKey" else "as=hear")
        link = Link(url)
        return true
    }

    private fun ready(off: Double) {
        offset = off
        changed()
        if (role == "host") { last = null; hostTick() }
        else {
            // The room hands over the last state it kept, which can be from
            // before the sharer went quiet; a fresh one follows at once.
            actAfter = mono() + FIRST_SETTLE
            if (want == null && hostGoneAt == 0.0) noWordBy = mono() + NO_SHARER
        }
    }

    private fun roomSaid(m: JsonObject) {
        val n = (m["n"] as? JsonPrimitive)?.takeIf { !it.isString }?.intOrNull
        if (role == "host" && n != null) {
            if (n > heard) { Pills.say("$n listening along"); last = null }
            heard = n
            changed()
            hostTick()
        }
        if (role == "hear" && m.str("t") == "gone" && hostGoneAt == 0.0) {
            hostGoneAt = mono()
            Pills.say("Lost the sharer, waiting")
            changed()
        }
    }

    /** [short]: the same for the status popup, which has one line. */
    private fun failed(why: String, short: String) {
        val was = role
        stop(quiet = true)
        error = was to why
        Pills.say("${if (was == "host") "Sharing" else "Listen along"} ended: $short", 5.0)
        changed()
    }

    // ---------------------------------------------------------------- sharing

    private fun state(): JsonObject {
        val r = reading()
        val tid = r?.tid.orEmpty()
        val m = r?.meta
        val out = linkedMapOf<String, JsonElement>(
            "tid" to JsonPrimitive(tid), "sp" to JsonPrimitive(spotifyOf(r)),
            "title" to JsonPrimitive(m?.title.orEmpty()), "artist" to JsonPrimitive(m?.artist.orEmpty()),
            "len" to JsonPrimitive(round(m?.length ?: 0.0, 2)), "pos" to JsonPrimitive(round(position(r), 3)),
            "on" to JsonPrimitive(r?.status == "Playing" && tid.isNotEmpty()))
        val art = m?.art.orEmpty()
        // Not one off a server at home: its address is the sharer's alone.
        if (art.length <= ART_MAX && CoverHosts.known(art)) out["art"] = JsonPrimitive(art)
        if (takes() && link?.asks == true) out["g"] = JsonPrimitive(1)     // listeners may suggest songs
        if (!m?.album.isNullOrEmpty() && r?.source == "local") out["album"] = JsonPrimitive(m!!.album)
        val (q, ident) = if (tid.isNotEmpty()) upcoming(out) else emptyList<JsonObject>() to emptyList()
        val qs = q.toMutableList(); val ids = ident.toMutableList()
        val size = compact(JsonObject(out)).size + 32 + 40
        while (qs.isNotEmpty() && size + 5 + compact(JsonArray(qs)).size > STATE_MAX) { qs.removeLast(); ids.removeLast() }
        out["q"] = JsonArray(qs)
        qNow = ids
        return JsonObject(out)
    }

    /** The next songs of the built-in player's queue, when it is the one followed, by name. */
    private fun upcoming(cur: Map<String, JsonElement>): Pair<List<JsonObject>, List<List<String>>> {
        val r = reading()
        val q = queue
        if (r?.source != "local" || q == null) return emptyList<JsonObject>() to emptyList()
        val out = ArrayList<JsonObject>(); val ident = ArrayList<List<String>>()
        for (t in q.upNext.take(UPCOMING)) {
            if (t.title.isEmpty()) continue
            if (out.isEmpty() && t.title == cur["title"]?.jsonPrimitive?.content && t.artist == cur["artist"]?.jsonPrimitive?.content) continue
            out += buildJsonObject {
                put("t", t.title.take(CUT)); put("a", t.artist.take(CUT)); put("l", round(t.length, 1))
            }
            ident += listOf("", "", t.title, t.artist)
        }
        return out to ident
    }

    private fun send(st: JsonObject): Boolean {
        val s = sealer ?: return false
        val full = JsonObject(st + mapOf("at" to JsonPrimitive(round(serverNow(), 3)), "v" to JsonPrimitive(1)))
        if (link?.send(s.seal(compact(full))) != true) return false
        last = full; lastMono = mono()
        if ("q" in st) qSent = qNow
        sentAt = mono()
        return true
    }

    private fun hostTick() {
        if (link?.up != true) return
        if (heard == 0) { last = null; return }       // nobody to tell: every message is counted
        val st = state()
        val key = st.str("tid") to (st["on"]?.jsonPrimitive?.booleanOrNull == true)
        val held = if (seen?.first == key) seen!!.second + 1 else 1
        seen = key to held
        val ident = qNow
        val qHeld = if (qSeen?.first == ident) qSeen!!.second + 1 else 1
        qSeen = ident to qHeld
        val l = last ?: run { send(st); return }
        if (mono() - sentAt < SEND_GAP) return
        val lastOn = l["on"]?.jsonPrimitive?.booleanOrNull == true
        if (key != (l.str("tid") to lastOn)) { if (held >= SETTLE_TICKS) send(st); return }
        if (st.str("art").isNotEmpty() && st.str("art") != l.str("art")) { send(st); return }
        val lastPos = l["pos"]?.jsonPrimitive?.doubleOrNull ?: 0.0
        val expect = lastPos + if (lastOn) mono() - lastMono else 0.0
        val pos = st["pos"]?.jsonPrimitive?.doubleOrNull ?: 0.0
        if (key.first.isNotEmpty() && abs(pos - expect) > JUMP) { send(st); return }
        strayed = if (key.first.isNotEmpty() && abs(pos - expect) > RESYNC) strayed + 1 else 0
        if (strayed >= SETTLE_TICKS && mono() - sentAt >= RESYNC_GAP) { strayed = 0; send(st); return }
        if (ident != qSent && qHeld >= SETTLE_TICKS && mono() - sentAt >= QUEUE_GAP) send(st)
    }

    // ---------------------------------------------------------------- listening

    private fun got(blob: ByteArray) {
        if (role == "host") { suggested(blob); return }
        if (role != "hear") return
        val raw = sealer?.unseal(blob) ?: return
        val st = runCatching { Json.parseToJsonElement(raw.decodeToString()) as? JsonObject }.getOrNull() ?: return
        if (st["v"]?.jsonPrimitive?.intOrNull != 1) return
        noWordBy = 0.0
        st.str("move").takeIf { it.length == 64 }?.let { hex ->
            // The sharer locked the room: the same share goes on in a fresh one.
            val to = runCatching { ByteArray(32) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }.getOrNull() ?: return
            link?.close(); secret = to; connect(""); return
        }
        (st["bye"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull?.let { back ->
            hostGoneAt = mono(); goneWait = back + BYE_MARGIN
            Pills.say("The sharer is restarting, waiting")
            changed(); return
        }
        if (hostGoneAt > 0) changed()
        hostGoneAt = 0.0; goneWait = HOST_WAIT
        (st["ans"] as? JsonObject)?.let { a ->
            // Someone else's suggestion is not ours to show.
            val t = a.str("t")
            if (sent.remove(t)) Pills.say("${if ((a["ok"] as? JsonPrimitive)?.booleanOrNull == true) "Accepted" else "Rejected"}: $t", 4.0)
            return
        }
        if (st["end"]?.jsonPrimitive?.booleanOrNull == true) {
            stop(quiet = true); Pills.say("The sharer stopped sharing"); return
        }
        val ok = st["tid"].isStr() && st["sp"].isStr() && st["pos"].isNum() && st["at"].isNum() &&
            (st["on"] as? JsonPrimitive)?.booleanOrNull != null
        if (!ok) return
        val old = want
        val new = old == null || old.str("tid") != st.str("tid")
        if (!new && st["q"] != old!!["q"] && st["on"] == old["on"] && abs(expected(st) - expected()) <= JUMP) {
            want = st; changed(); return   // only the queue changed: no new hold, no new seeks
        }
        want = st; gotAt = mono()
        seeks = 0; seekAt = 0.0; toggleAt = 0.0
        errs.clear(); landing = null; endArmed = ""
        if (new) asked = null
        changed()
        hearTick()
    }

    fun expected(): Double = expected(want)

    private fun expected(w: JsonObject?): Double {
        w ?: return 0.0
        var pos = w["pos"]?.jsonPrimitive?.doubleOrNull ?: 0.0
        if (w["on"]?.jsonPrimitive?.booleanOrNull == true) pos += max(0.0, serverNow() - (w["at"]?.jsonPrimitive?.doubleOrNull ?: 0.0))
        return pos
    }

    private fun ours(w: JsonObject, tid: String) = tid.isNotEmpty() && (tid == w.str("tid") || tid == w.str("sp") || tid == mine[w.str("tid")])

    private fun hearTick() {
        val w = want
        if (hostGoneAt > 0 && mono() - hostGoneAt > goneWait) {
            stop(quiet = true); Pills.say("The sharer didn't come back"); return
        }
        if (w == null && noWordBy > 0 && mono() > noWordBy) {
            stop(quiet = true); Pills.say("Nobody is sharing there now"); return
        }
        if (w == null || mono() < actAfter) return
        val now = mono()
        val r = reading()
        val tid = r?.tid.orEmpty()
        val playing = r?.status == "Playing"
        var fresh = now - gotAt < HOLD
        val on = w["on"]?.jsonPrimitive?.booleanOrNull == true
        if (w.str("tid").isEmpty()) {
            if (playing && fresh && now - toggleAt > 2.0) { toggleAt = now; follow.nowPlaying.toggle() }
            return
        }
        val ending = over(w)
        if (!ours(w, tid)) {
            if (hostGoneAt > 0) return
            if (ending) {
                if (playing && now - toggleAt > 2.0) { toggleAt = now; follow.nowPlaying.toggle() }
                return
            }
            play(w, tid, now)
            return
        }
        if (asked != null) { asked = null; gotAt = now; fresh = true }
        if (ending && hostGoneAt == 0.0) {
            if (!playing) return
            armEnd(tid, r)
        }
        if (fresh && playing != on && now - toggleAt > 2.0) { toggleAt = now; follow.nowPlaying.toggle(); return }
        if (!on || !playing || ending) { errs.clear(); return }
        step(r, now)
    }

    /**
     * Keep in step: one read a tick of how far ahead of the sharer we are; a
     * seek once the median of them is past DRIFT, aimed ahead by what seeks
     * here lose (learnt per player, as the desktop's `_step`).
     */
    private fun step(r: Reading?, now: Double) {
        if (now - seekAt < 0.6) return
        val err = position(r) - expected()
        val here = r?.source == "local"
        var fine = false
        landing?.let { (after, wasHere, leadUsed) ->
            if (now >= after && wasHere == here) {
                val lead = min(LEAD_MAX, max(0.0, leadUsed - err))
                leads[here] = leads[here]?.let { 0.5 * it + 0.5 * lead } ?: lead
                landing = null
                if (abs(err) <= DRIFT) seeks = 0
                fine = abs(err) > FINE && fineLeft > 0
                fineLeft = if (fine) fineLeft - 1 else 0
            }
        }
        if (fine) errs.clear()
        else {
            errs.addLast(err); while (errs.size > ERRS) errs.removeFirst()
            val far = abs(err) > 4 * DRIFT
            if (!far && errs.size < ERRS) return
            val mid = errs.sorted()[errs.size / 2]
            if (abs(if (far) err else mid) <= DRIFT || seeks >= SEEKS_PER_EVENT || now - seekAt <= SEEK_REST) return
            fineLeft = FINE_TRIES
        }
        val lead = leads[here] ?: LEAD
        seekAt = now; seeks++
        errs.clear()
        landing = Triple(now + LANDED, here, lead)
        val to = expected() + lead
        if (follow.nowPlaying.seek(to)) follow.clock.seek(to)
    }

    private fun over(w: JsonObject): Boolean {
        val len = w["len"]?.jsonPrimitive?.doubleOrNull ?: 0.0
        return w["on"]?.jsonPrimitive?.booleanOrNull == true && len > 0 && expected() > len - END_NEAR
    }

    /** Pause our copy just before it ends, so our own autoplay never sounds before the sharer's next song. */
    private fun armEnd(tid: String, r: Reading?) {
        val length = r?.meta?.length?.takeIf { it > 0 } ?: want?.get("len")?.jsonPrimitive?.doubleOrNull ?: 0.0
        val left = length - position(r)
        if (endArmed == tid || left <= 0.0 || left >= 1.5) return
        endArmed = tid
        main.postDelayed({
            val now = reading()
            if (role == "hear" && endArmed == tid && now?.tid == tid && now.status == "Playing") {
                toggleAt = mono(); follow.nowPlaying.toggle()
            }
        }, (max(0.0, left - END_LEAD) * 1000).toLong())
    }

    /** Start the sharer's song here, where "Play songs in" says: the phone's file, Spotify, or streamed here. */
    private fun play(w: JsonObject, tid: String, now: Double) {
        asked?.let { a ->
            if (a.tid == w.str("tid")) {
                if (tid.isNotEmpty() && tid != a.ourTid && (a.here || w.str("sp").isEmpty())) mine[w.str("tid")] = tid
                else if (now - a.at > PLAY_WAIT && warned != w.str("tid")) {
                    warned = w.str("tid")
                    Pills.say("Couldn't play: ${w.str("title").ifEmpty { "the sharer's song" }}", 4.0)
                }
                return
            }
        }
        val q = queue ?: return
        val sp = w.str("sp").takeIf { spotifyId(it) }.orEmpty()     // 1.0.01 sent made-up ones too
        val first = SpTrack(if (sp.isNotEmpty()) "spotify:track:$sp" else "", w.str("title"), w.str("artist"),
            w.str("album"), w.str("art").takeIf { it.length <= ART_MAX && CoverHosts.known(it) }.orEmpty(), w["len"]?.jsonPrimitive?.doubleOrNull ?: 0.0)
        if (first.title.isEmpty() && first.uri.isEmpty()) return
        val rest = (w["q"] as? JsonArray).orEmpty().mapNotNull { e ->
            val o = e as? JsonObject ?: return@mapNotNull null
            val t = o.str("t"); val s = o.str("s").takeIf { spotifyId(it) }.orEmpty()
            if (t.isEmpty() && s.isEmpty()) null
            else SpTrack(if (s.isNotEmpty()) "spotify:track:$s" else "", t, o.str("a"), "", "", o["l"]?.jsonPrimitive?.doubleOrNull ?: 0.0)
        }
        val playHere = playIn() == "Mild Lyrics" || (playIn() == "Auto" && reading()?.source == "local")
        asked = Asked(w.str("tid"), now, tid, playHere)
        seeks = 0
        Thread {
            val said = runCatching { SpotifyLib.play(app, follow.nowPlaying, q, playIn(), listOf(first) + rest, 0, playHere) }.getOrNull()
            if (said != null) main.post { Pills.say(said) }
        }.start()
    }

    // ---------------------------------------------------------------- suggestions

    private fun takes() = guests() == "ask" || guests() == "add"

    /** Listening, to a sharer who takes suggestions, through a room that passes them on. */
    fun canSuggest(): Boolean = role == "hear" && link?.up == true && link?.asks == true && want?.get("g").isNum()

    /** Send the sharer a song to queue, sealed like a state. */
    fun suggest(title: String, artist: String, length: Double, spotify: String = "") {
        if (!canSuggest()) return
        val now = mono()
        if (now - suggAt < ASK_GAP) { Pills.say("One suggestion at a time"); return }
        val t = title.trim().take(CUT)
        if (t.isEmpty()) return
        val blob = sealer?.seal(compact(buildJsonObject {
            put("v", 1)
            putJsonObject("ask") {
                put("t", t); put("a", artist.take(CUT)); put("l", round(length, 1))
                if (spotifyId(spotify)) put("s", spotify)
            }
        })) ?: return
        if (blob.size > ASK_MAX || link?.send(blob) != true) { Pills.say("Couldn't suggest that song"); return }
        suggAt = now
        sent.addLast(t); while (sent.size > ASKS_HELD) sent.removeFirst()
        Pills.say("Suggested: $t")
    }

    /** Sharing: a listener's suggestion arrived. Checked, then queued or asked about. */
    private fun suggested(blob: ByteArray) {
        if (!takes() || blob.size > ASK_MAX) return
        val e = sealer?.unseal(blob)?.let { raw -> runCatching { Json.parseToJsonElement(raw.decodeToString()) as? JsonObject }.getOrNull() }
            ?.get("ask") as? JsonObject ?: return
        val t = e.str("t").trim().take(CUT)
        if (t.isEmpty()) return
        val now = mono()
        // More than a room of friends sends: dropped, unsaid.
        if ((suggTimes.size == ASKS_A_MINUTE && now - suggTimes.first() < 60.0) || suggs.size >= ASKS_HELD) return
        suggTimes.addLast(now); while (suggTimes.size > ASKS_A_MINUTE) suggTimes.removeFirst()
        val g = Guest(t, e.str("a").take(CUT), ((e["l"] as? JsonPrimitive)?.takeIf { !it.isString }?.doubleOrNull ?: 0.0).coerceIn(0.0, 7200.0))
        if (guests() == "add") take(g) else { suggs.addLast(g); if (asking == null) asking = suggs.removeFirstOrNull() }
    }

    /** The card's answer. */
    fun answered(g: Guest, yes: Boolean) {
        if (asking !== g) return
        if (yes) take(g) else answer(g, false)
        asking = suggs.removeFirstOrNull()
    }

    private fun take(g: Guest) {
        val q = queue
        // Another app's queue cannot be added to from here.
        if (q == null || !(playIn() == "Mild Lyrics" || reading()?.source == "local")) {
            Pills.say("Couldn't queue: ${g.title}", 4.0)
            answer(g, false); return
        }
        q.enqueueGuest(Queue.Named(g.title, g.artist, "", g.length, ""))
        Pills.say("Listener added: ${g.title}")
        answer(g, true)
        resend()
    }

    /** Tell the room what became of it: past the size of a state, so the room does not keep it as one. */
    private fun answer(g: Guest, ok: Boolean) {
        if (role != "host") return
        val body = compact(buildJsonObject { put("v", 1); putJsonObject("ans") { put("t", g.title); put("ok", ok) } })
        sealer?.seal(body + ByteArray(max(0, STATE_MAX + 1 - 32 - body.size)) { ' '.code.toByte() })?.let { link?.send(it) }
    }

    // ---------------------------------------------------------------- the socket

    /** One WebSocket to a listen room; reconnects by itself after a drop. */
    private inner class Link(private val url: String) {
        @Volatile var up = false
        /** The room passes listeners' suggestions on. */
        var asks = false
        private var ws: WebSocket? = null
        private var closed = false
        private var openedOnce = false
        private var tries = 0           // reconnects in a row that did not open
        private var drops = 0           // and drops since it last held for STEADY: the back-off's place
        private var upAt = 0L
        private val late = Runnable {
            if (!up && ws != null) { ws?.cancel(); ws = null; again("Mild Lyrics' server did not answer", "no answer") }
        }

        init { open() }

        private fun open() {
            if (closed) return
            main.postDelayed(late, OPEN_WAIT_MS)
            val mineWs = arrayOfNulls<WebSocket>(1)
            mineWs[0] = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
                override fun onMessage(webSocket: WebSocket, text: String) { main.post { if (ws === webSocket) text(text) } }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    val b = bytes.toByteArray(); main.post { if (ws === webSocket && link === this@Link) got(b) }
                }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    main.post { if (ws === webSocket) dropped(response?.let { "${it.code} ${it.message}" } ?: (t.message ?: "no answer"), response?.code ?: 0) }
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    webSocket.close(1000, null)
                    main.post { if (ws === webSocket) dropped(reason.ifEmpty { "the connection closed" }, code) }
                }
            })
            ws = mineWs[0]
        }

        private fun text(t: String) {
            val m = runCatching { Json.parseToJsonElement(t) as? JsonObject }.getOrNull() ?: return
            if (m.str("t") == "you") {
                val now = (m["now"] as? JsonPrimitive)?.doubleOrNull ?: return
                up = true; openedOnce = true; tries = 0; upAt = SystemClock.elapsedRealtime()
                asks = (m["ask"] as? JsonPrimitive)?.takeIf { !it.isString }?.booleanOrNull == true
                main.removeCallbacks(late)
                if (link === this) { ready(now / 1000.0 - wall()); roomSaid(m) }
            } else if (link === this) roomSaid(m)
        }

        private fun dropped(why: String, code: Int) {
            if (closed) return
            if (up && SystemClock.elapsedRealtime() - upAt > STEADY_MS) drops = 0
            ws = null; up = false
            main.removeCallbacks(late)
            if (link !== this) return
            changed()
            if (code == FLOODED || code == 403 || code == 404) { closed = true; failed(plain(why, code), brief(code)); return }
            again(plain(why, code), brief(code))
        }

        private fun again(why: String, short: String) {
            if (closed) return
            if (!openedOnce || tries >= TRIES) { closed = true; if (link === this) failed(why, short); return }
            // A room that greets and drops at once is backed off from too, so the wait goes by drops.
            val wait = BACK_OFF[min(drops, BACK_OFF.size - 1)]
            tries++
            drops++
            main.postDelayed({ if (!closed && ws == null) open() }, wait * 1000L)
        }

        fun send(data: ByteArray): Boolean {
            val w = ws ?: return false
            if (!up) return false
            return w.send(data.toByteString())
        }

        fun close() {
            closed = true
            main.removeCallbacks(late)
            ws?.close(1000, "bye"); ws = null; up = false
        }
    }

    companion object {
        private const val TAG = "Listen"
        @Volatile private var one: ListenAlong? = null
        fun get(context: Context): ListenAlong =
            one ?: synchronized(this) { one ?: ListenAlong(context).also { one = it } }

        /** An invite somebody opened (a link): asked about on screen. */
        var offered by mutableStateOf<String?>(null)

        const val TICK_MS = 500L
        const val SETTLE_TICKS = 2
        const val SEND_GAP = 1.0
        const val JUMP = 2.0
        const val DRIFT = 0.25
        const val ERRS = 4
        const val SEEK_REST = 4.0
        const val LEAD = 0.1
        const val LEAD_MAX = 1.5
        const val LANDED = 1.5
        const val FINE = 0.08
        const val FINE_TRIES = 2
        const val RESYNC = 0.3
        const val RESYNC_GAP = 10.0
        const val SEEKS_PER_EVENT = 3
        const val HOLD = 10.0
        const val PLAY_WAIT = 8.0
        const val OPEN_WAIT_MS = 15000L
        const val PING_S = 25L
        /** A link up this long starts the back-off over when it drops. */
        const val STEADY_MS = 60_000L
        val BACK_OFF = longArrayOf(2, 5, 15, 30, 60)
        const val TRIES = 12
        const val HOST_WAIT = 15 * 60.0
        const val FIRST_SETTLE = 0.8
        const val SKIP_AGAIN = 5.0
        const val END_NEAR = 2.0
        const val END_LEAD = 0.25
        const val FLOODED = 4029
        const val BYE_MARGIN = 15.0
        const val NO_SHARER = 20.0
        const val UPCOMING = 7
        const val QUEUE_GAP = 3.0
        const val STATE_MAX = 1024
        const val CUT = 80
        const val ASK_MAX = 400
        const val ASK_GAP = 6.0
        const val ASKS_HELD = 8
        const val ASKS_A_MINUTE = 10
        const val ART_MAX = 300
        private val SPOTIFY_ID = Regex("[A-Za-z0-9]{22}")
        private val MADE = Regex("[0-9a-f]{22}")
        /** A real one: a song without gets a key of the same length, in hex ([lyrics.clock.songKey]). */
        fun spotifyId(id: String) = SPOTIFY_ID.matches(id) && !MADE.matches(id)
        private val INVITE = Regex("""(?:ml-listen:|mild-lyrics://listen/?|/l#)([A-Za-z0-9_-]{43})""")

        fun codeOf(secret: ByteArray): String = Base64.getUrlEncoder().withoutPadding().encodeToString(secret)
        fun inviteText(secret: ByteArray) = "Listen along with me in Mild Lyrics: ml-listen:${codeOf(secret)}"
        fun readInvite(text: String?): ByteArray? {
            val m = INVITE.find(text ?: return null) ?: return null
            return runCatching { Base64.getUrlDecoder().decode(m.groupValues[1]) }.getOrNull()?.takeIf { it.size == 32 }
        }

        /** JSON as sent: no spaces, UTF-8 (a state has a size limit). */
        fun compact(e: JsonElement): ByteArray = Json.encodeToString(JsonElement.serializer(), e).toByteArray()

        private fun round(v: Double, places: Int): Double {
            val k = Math.pow(10.0, places.toDouble()); return Math.round(v * k) / k
        }

        private fun plain(why: String, code: Int) = when (code) {
            404 -> "the server has no listen along"
            403 -> "somebody else is sharing in that room"
            429 -> "that listen along is full"
            FLOODED -> "the server closed it for sending too much"
            else -> why
        }
        private fun brief(code: Int) = when (code) {
            404 -> "not on this server"
            403 -> "already in use"
            429 -> "it's full"
            FLOODED -> "too much sent"
            else -> "no connection"
        }
    }
}

private fun JsonObject.str(k: String): String = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: ""
private fun JsonElement?.isStr() = (this as? JsonPrimitive)?.isString == true
private fun JsonElement?.isNum() = (this as? JsonPrimitive)?.let { !it.isString && it.doubleOrNull != null } == true
