package lyrics.app

import android.content.Context
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.util.UnstableApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import lyrics.player.ListSong
import lyrics.player.Lists
import lyrics.player.Smart
import lyrics.player.SmartList
import lyrics.player.SmartRule
import lyrics.player.SmartRules
import lyrics.player.SmartSong
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Playlists that fill themselves from rules over what was played, the likes and the songs here. */
@UnstableApi
object Smarts {
    const val FILE = "smart-playlists.json"
    private var file: File? = null
    var lists by mutableStateOf<List<SmartList>>(emptyList())
        private set
    /** The rules being made or changed: a playlist's id, "" for a new one. */
    var editing by mutableStateOf<String?>(null)

    fun load(ctx: Context) {
        if (file != null) return
        file = File(ctx.filesDir, FILE)
        lists = runCatching {
            val a = JSONArray(file!!.readText())
            (0 until a.length()).map { a.getJSONObject(it) }.map { o ->
                SmartList(o.getString("id"), o.getString("name"), o.optLong("created"), Smart.rules(o.optJSONObject("rules")))
            }
        }.getOrDefault(emptyList())
    }

    private fun save(new: List<SmartList>) {
        lists = new
        val a = JSONArray()
        for (s in new) a.put(JSONObject().put("id", s.id).put("name", s.name).put("created", s.created).put("rules", Smart.json(s.rules)))
        val to = file ?: return
        runCatching { File(to.path + ".tmp").apply { writeText(a.toString()) }.renameTo(to) }
    }

    fun of(id: String) = lists.firstOrNull { it.id == id }

    fun put(id: String, name: String, rules: SmartRules): SmartList {
        val old = of(id)
        val s = SmartList(old?.id ?: java.util.UUID.randomUUID().toString().replace("-", "").take(12), name.trim(), old?.created ?: System.currentTimeMillis(), Smart.clean(rules))
        save(if (old == null) listOf(s) + lists else lists.map { if (it.id == id) s else it })
        return s
    }

    fun delete(id: String) {
        val at = lists.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        val gone = lists[at]
        save(lists.filterIndexed { i, _ -> i != at })
        Undo.offer("Deleted “${gone.name}”; its songs stay where they are") { save(lists.toMutableList().apply { add(at.coerceIn(0, size), gone) }) }
    }

    /** Every song known here, once. Made on a worker's thread. */
    fun pool(ctx: Context, queue: Queue, likes: Likes, kept: List<lyrics.player.Track>): List<SmartSong> {
        val heard = Heard.get(ctx)
        fun row(r: Heard.Row) = ListSong(r.title, r.artist, r.album, r.length, r.art.takeIf { it.startsWith("http") }.orEmpty())
        val log = heard.log()
        return Smart.pool(
            plays = log.filter { !it.skip }.map { row(it) to it.at },
            skips = heard.skips().map { ListSong(it.title, it.artist) to it.at },
            liked = likes.named().map { (t, a, al) -> ListSong(t, a, al) } + likes.among(queue.tracks).map { ListSong(it.title, it.artist, it.album, it.length) },
            lists = Mine.lists.flatMap { it.songs },
            here = queue.tracks.map { ListSong(it.title, it.artist, it.album, it.length) } +
                kept.map { ListSong(it.title, it.artist, it.album, it.length, queue.artOf(it)?.takeIf { a -> a.startsWith("http") }.orEmpty(), it.uri.takeIf { u -> u.startsWith("https://") }.orEmpty()) },
            now = System.currentTimeMillis())
    }

    /** Songs not played yet that the rules let in; asks the catalogue. Blocking. */
    fun new(songs: List<SmartSong>, rules: SmartRules, kindOf: (ListSong) -> String?): List<SmartSong> {
        val now = System.currentTimeMillis()
        val known = Smart.pick(songs, rules.copy(limit = 0), now, kindOf = kindOf)
        val by = HashMap<String, List<ListSong>?>()
        fun asked(name: String) = by.getOrPut(name.lowercase()) { if (Offline.now) emptyList() else Catalogue.songsBy(name)?.map { ListSong(it.title, it.artist, it.album, it.length, it.art) } }
        // "linkin" is no artist: the ones known with it in their name.
        val names = Smart.named(rules).flatMap { t -> if (Offline.now || asked(t) != null) listOf(t) else Smart.artistsIn(songs, t, 3) }
            .ifEmpty { if (Smart.named(rules).isEmpty()) Smart.artistsIn(known) else emptyList() }
        return Smart.fresh(songs, rules, names.mapNotNull { asked(it) }, known, now, kindOf)
    }
}

/** What the rules make now: every song known, those that fit, and whether more are still being asked for. */
private class Made(val known: Int, val fit: Int, val new: Int, val songs: List<ListSong>, val waits: Boolean)

@UnstableApi
@Composable
private fun rememberMade(rules: SmartRules, seed: String, queue: Queue, kinds: Kinds, likes: Likes, wait: Long = 0): Made? {
    val ctx = LocalContext.current
    val kept = rememberKept(queue)
    val heard = remember { Heard.get(ctx) }
    val pool by produceState<List<SmartSong>?>(null, heard.version, likes.version, queue.tracks, kept, Mine.lists) {
        value = withContext(Dispatchers.Default) { Smarts.pool(ctx, queue, likes, kept) }
    }
    val got by produceState<Made?>(null, pool, rules, Offline.now) {
        val songs = pool ?: return@produceState
        if (wait > 0) delay(wait)
        val kind = { s: ListSong -> kinds.ofNames(s.title, s.artist) }
        val now = System.currentTimeMillis()
        fun made(new: List<SmartSong>, waits: Boolean): Made {
            val open = rules.copy(limit = 0, order = "title")
            val all = Smart.pick(songs, open, now, kindOf = kind).size
            return Made(songs.size, all, if (new.isEmpty()) 0 else Smart.pick(songs, open, now, kindOf = kind, new = new).size - all,
                        Smart.pick(songs, rules, now, seed, kind, new).map { it.song }, waits)
        }
        value = withContext(Dispatchers.IO) { made(emptyList(), rules.fresh) }
        if (rules.fresh) value = withContext(Dispatchers.IO) { made(runCatching { Smarts.new(songs, rules, kind) }.getOrDefault(emptyList()), false) }
    }
    return got
}

@OptIn(ExperimentalFoundationApi::class)
@UnstableApi
@Composable
fun SmartRow(s: SmartList, onOpen: () -> Unit) =
    PlaceRow(s.name, "Smart playlist · Mild Lyrics", null, null, tile = placeholderOf(hueFor(s.name)), onLong = { Smarts.editing = s.id }, onOpen = onOpen)

@UnstableApi
@Composable
fun SmartPage(page: LibPage.Smart, queue: Queue, kinds: Kinds, likes: Likes, nav: Nav, bottom: Dp) {
    val ctx = LocalContext.current
    remember { Smarts.load(ctx); Mine.load(ctx); true }
    val s = Smarts.of(page.id)
    if (s == null) { LaunchedEffect(Unit) { nav.lib.removeAll { it == page } }; return }
    val made = rememberMade(s.rules, s.id, queue, kinds, likes)
    val songs = made?.songs.orEmpty()
    val side = sideways()
    fun play(i: Int, shuffle: Boolean = false) = queue.playNamed(songs.map { it.named() }, i, shuffle)
    val save: @Composable () -> Unit = { DownloadButton(queue, nav, remember(songs) { songs.map { it.named() } }, s.name, small = true) }
    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 14.dp), contentPadding = PaddingValues(bottom = bottom)) {
        item(key = "head") {
            val changes: @Composable RowScope.() -> Unit = {
                SmallButton("Edit rules", icon = Icons.pencil) { Smarts.editing = s.id }
                SmallButton("Delete", icon = TRASH) { nav.lib.removeAll { it == page }; Smarts.delete(s.id) }
            }
            Row(Modifier.padding(start = 6.dp, end = 6.dp, top = 6.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                ListArt(songs.take(24), s.name, queue, if (side) 88.dp else 104.dp, 10.dp)
                Column(Modifier.weight(1f).padding(start = 16.dp)) {
                    Text(s.name, color = Mild.t, fontSize = 24.sp, fontWeight = FontWeight.Black, lineHeight = 29.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Text(Smart.said(s.rules) + (if (made != null) " · ${songsSaid(songs.size)}" else "") + if (made?.waits == true) " · looking for more…" else "",
                         color = Mild.t(0.62f), fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium, maxLines = if (side) 2 else 5,
                         overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp))
                    if (side) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (songs.isNotEmpty()) {
                            SmallButton("Play", primary = true, icon = Icons.playFill) { play(0) }
                            SmallButton("Shuffle", icon = Icons.shuffle) { play(0, shuffle = true) }
                            save()
                        }
                        changes()
                    }
                }
            }
            if (!side && songs.isNotEmpty()) Row(Modifier.fillMaxWidth().padding(start = 6.dp, end = 6.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton("Play", primary = true, icon = Icons.playFill, modifier = Modifier.weight(1f)) { play(0) }
                SmallButton("Shuffle", icon = Icons.shuffle, modifier = Modifier.weight(1f)) { play(0, shuffle = true) }
                save()
            }
            if (!side) Row(Modifier.padding(start = 6.dp, end = 6.dp, bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) { changes() }
        }
        if (made != null && songs.isEmpty() && !made.waits) item { Note("No song fits its rules now. It fills itself as you play and like songs.") }
        rows(songs, side, key = { _, x -> x.row }) { i, x -> ListSongRow(x, queue, kinds) { play(i) } }
    }
}

/** A song of a playlist, by its names: where it plays from here, what lyrics it has, and its menu. */
@OptIn(ExperimentalFoundationApi::class)
@UnstableApi
@Composable
fun ListSongRow(s: ListSong, queue: Queue, kinds: Kinds, from: Pair<String, ListSong>? = null, onPlay: () -> Unit) {
    val here = remember(s, queue.tracks.size) { queue.localNamed(s.title, s.artist) }
    val more = {
        SongMenu.open = (here?.ref(queue.artOf(here)) ?: SongRef(s.title, s.artist, s.album, s.art.ifEmpty { null }, s.length,
                                                               if (s.stream.isEmpty()) null else queue.trackFor(s.named()))).copy(from = from)
    }
    val kind = if (here != null) kindOf(kinds, here) else {
        val got by produceState("", s) {
            value = withContext(KindLane) { kinds.ofNames(s.title, s.artist, "") }
                .takeIf { it == "syllable" || it == "line" }?.let { Kinds.label(it) }.orEmpty()
        }
        got
    }
    val on = queue.playing?.let { Lists.songKey(it.title, it.artist) == s.key } == true
    val away = remember(s, Offline.now, Offline.kept, queue.tracks.size) { Offline.away(here ?: Offline.named(s.title, s.artist, s.length)) }
    val tv = tvRow()
    Row(Modifier.fillMaxWidth().alpha(if (away) AWAY else 1f).clip(RoundedCornerShape(8.dp)).tvRow(tv, more)
        .combinedClickable(onClick = onPlay, onLongClick = more, onLongClickLabel = "More for ${s.title}")
        .padding(start = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        SongArt(s, queue)
        TwoLines(s.title, s.artist, Modifier.weight(1f).padding(start = 12.dp), titleColor = if (on) Mild.PINK else Mild.t)
        if (kind.isNotEmpty()) Badge(kind, modifier = Modifier.padding(start = 8.dp))
        MoreButton(Mild.t, s.title, tv, more)
    }
}

/** A value that opens its choices. */
@Composable
private fun Picked(shown: String, options: List<Pair<String, String>>, label: String, modifier: Modifier = Modifier, onPick: (String) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(modifier) {
        Row(Modifier.fillMaxWidth().heightIn(min = 40.dp).clip(RoundedCornerShape(10.dp)).background(Mild.t(0.08f)).clickable(onClickLabel = label) { open = true }
            .padding(start = 12.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(shown, color = Mild.t, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
            Glyph(Icons.chevronDown, 14.dp, Mild.t(0.6f), Modifier.padding(start = 4.dp))
        }
        DropdownMenu(open, { open = false }, containerColor = Mild.card.copy(alpha = 1f)) {
            for ((k, l) in options) DropdownMenuItem(text = { Text(l, color = if (l == shown) Mild.PINK else Mild.t, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) },
                                                     onClick = { open = false; onPick(k) })
        }
    }
}

@Composable
private fun Typed(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier, number: Boolean = false, unit: String = "") {
    val source = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    Row(modifier.heightIn(min = 40.dp).tvRing(source).clip(RoundedCornerShape(10.dp)).background(Mild.t(0.08f)).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty()) Text(hint, color = Mild.t(0.42f), fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            BasicTextField(value, onChange, singleLine = true, interactionSource = source, cursorBrush = SolidColor(Mild.PINK), modifier = Modifier.fillMaxWidth().tvField(),
                textStyle = TextStyle(color = Mild.t, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold),
                keyboardOptions = KeyboardOptions(keyboardType = if (number) KeyboardType.Decimal else KeyboardType.Text))
        }
        if (unit.isNotEmpty()) Text(unit, color = Mild.t(0.55f), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

/** A rule while it is being typed: its value stays as written. */
private class Draft(f: String, op: String, value: String) {
    var f by mutableStateOf(f)
    var op by mutableStateOf(op)
    var value by mutableStateOf(value)
    val kind get() = Smart.FIELDS.getValue(f).kind
    fun rule() = when (kind) {
        "text", "lyrics" -> SmartRule(f, op, text = value)
        "" -> SmartRule(f, op)
        else -> SmartRule(f, op, value.replace(',', '.').toDoubleOrNull() ?: 0.0)
    }
}

private fun draft(r: SmartRule): Draft {
    val kind = Smart.FIELDS.getValue(r.f).kind
    return Draft(r.f, r.op, if (kind == "text" || kind == "lyrics") r.text else if (kind.isEmpty()) "" else if (r.n == Math.floor(r.n)) r.n.toLong().toString() else r.n.toString())
}

/** The rules' sheet, for a new smart playlist or one to change, saying how many songs fit as they are made. */
@UnstableApi
@Composable
fun SmartHost(queue: Queue, kinds: Kinds, nav: Nav, likes: Likes) {
    val ctx = LocalContext.current
    val id = Smarts.editing ?: return
    remember { Smarts.load(ctx); true }
    val old = Smarts.of(id)
    var name by remember(id) { mutableStateOf(old?.name.orEmpty()) }
    var any by remember(id) { mutableStateOf(old?.rules?.any == true) }
    var fresh by remember(id) { mutableStateOf(old?.rules?.fresh == true) }
    var order by remember(id) { mutableStateOf((old?.rules ?: Smart.NEW).order) }
    var limit by remember(id) { mutableIntStateOf((old?.rules ?: Smart.NEW).limit) }
    val drafts = remember(id) { mutableStateListOf<Draft>().apply { addAll((old?.rules ?: Smart.NEW).rules.map(::draft)) } }
    val rules = Smart.clean(SmartRules(any, fresh, order, limit, drafts.map { it.rule() }))
    val made = rememberMade(rules, id, queue, kinds, likes, wait = if (fresh) 600 else 150)
    fun close() { Smarts.editing = null }
    MildSheet(onClose = ::close, color = Mild.card, overWords = false) {
        Column(Modifier.fillMaxHeight(if (sideways()) 1f else 0.88f).imePadding()) {
            Row(Modifier.padding(start = 22.dp, end = 14.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Smart playlist", color = Mild.t, fontSize = 20.sp, fontWeight = FontWeight.Black, modifier = Modifier.weight(1f))
                SmallButton("Save", primary = true, enabled = name.isNotBlank()) {
                    val s = Smarts.put(id, name, rules)
                    close()
                    if (old == null) nav.open(LibPage.Smart(s.id))
                }
            }
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                MildField(name, { name = it }, "Name")
                Seg(listOf("all" to "Every rule", "any" to "Any rule"), if (any) "any" else "all", Modifier.fillMaxWidth(), fill = true, fontSize = 14.sp) { any = it == "any" }
                for (d in drafts) key(d) {
                    val field = Smart.FIELDS.getValue(d.f)
                    Column(Modifier.clip(RoundedCornerShape(12.dp)).background(Mild.t(0.05f)).padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Picked(field.label, Smart.FIELDS.map { (k, f) -> k to f.label }, "Pick what it is about", Modifier.weight(1f)) { k ->
                                if (Smart.FIELDS.getValue(k).kind != d.kind) d.value = when (Smart.FIELDS.getValue(k).kind) { "lyrics" -> Smart.LYRICS.keys.first(); "days" -> "30"; "minutes" -> "4"; "number" -> "5"; else -> "" }
                                d.f = k; d.op = Smart.FIELDS.getValue(k).ops[0]
                            }
                            RoundIcon(Icons.closeBold, "Remove this rule", size = 40.dp, glyph = 12.dp, tint = Mild.t(0.7f)) { drafts.remove(d) }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Picked(d.op, field.ops.map { it to it }, "Pick how it compares", Modifier.weight(1f)) { d.op = it }
                            when (field.kind) {
                                "" -> {}
                                "text" -> Typed(d.value, { d.value = it }, "any part of it", Modifier.weight(1f))
                                "lyrics" -> Picked(d.value, Smart.LYRICS.keys.map { it to it }, "Pick which lyrics", Modifier.weight(1f)) { d.value = it }
                                else -> Typed(d.value, { v -> d.value = v.filter { it.isDigit() || it == '.' || it == ',' }.take(6) }, "0", Modifier.weight(0.6f), number = true,
                                              unit = when (field.kind) { "days" -> "days"; "minutes" -> "min"; else -> "" })
                            }
                        }
                    }
                }
                SmallButton("Add a rule", icon = Icons.plus) { drafts.add(Draft("liked", Smart.IS, "")) }
                Row(Modifier.padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Also songs not played yet, by the artists named or the ones that fit", color = Mild.t, fontSize = 14.5.sp, lineHeight = 19.sp,
                         fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f).padding(end = 12.dp))
                    MildSwitch(fresh, "Also songs not played yet") { fresh = it }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Picked(Smart.ORDERS.getValue(order), Smart.ORDERS.toList(), "Pick the order", Modifier.weight(1f)) { order = it }
                    fun most(n: Int) = if (n > 0) "At most $n songs" else "Every song"
                    Picked(most(limit), Smart.LIMITS.map { "$it" to most(it) }, "Pick how many", Modifier.weight(1f)) { limit = it.toInt() }
                }
                Text(made?.let { m ->
                    "%,d of %s fit now".format(m.fit, songsSaid(m.known)) + (if (m.new > 0) ", and %,d not played yet".format(m.new) else "") +
                        if (m.waits) ", looking for more…" else if (limit in 1 until m.fit + m.new) "; $limit are kept" else ""
                }.orEmpty(), color = Mild.t(0.62f), fontSize = 13.5.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(bottom = 24.dp))
            }
        }
    }
}
