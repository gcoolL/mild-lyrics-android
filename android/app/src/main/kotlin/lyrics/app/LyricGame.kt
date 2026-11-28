package lyrics.app

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import lyrics.syllables.Piece
import lyrics.syllables.Row
import org.json.JSONObject
import java.io.File
import java.text.Normalizer

/**
 * Lyric games over the lyrics, the desktop's `lyric_game.py`: Gaps (type the
 * blanked words as they are sung; the song waits at a missed gap) and Type
 * along (type the line in time). Typing matches on a fold -- letters and
 * digits only, no case, no accents -- and a line in another script is played
 * on its romanisation.
 */
object Games {
    val MODES = listOf("Gaps: easy", "Gaps: medium", "Gaps: hard", "Type along")
    val SHARE = mapOf("Gaps: easy" to 0.12, "Gaps: medium" to 0.28, "Gaps: hard" to 0.5)
    const val MIN_LETTERS = 3
    const val BLANK = '_'
    const val WORD_POINTS = 10; const val IN_TIME = 5; const val SLIP = 2
    const val LETTER_POINTS = 1; const val LINE_BONUS = 5
    const val GRACE = 0.6
    private val LATIN = Regex("^[\\u0000-\\u024F\\u1E00-\\u1EFF\\u2010-\\u2027]*$")

    fun fold(s: String): String {
        val n = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD)
        return buildString { for (c in n) if (c.isLetterOrDigit() && Character.getType(c) != Character.NON_SPACING_MARK.toInt()) append(c) }
    }

    fun mask(text: String) = text.map { if (fold(it.toString()).isNotEmpty()) BLANK else it }.joinToString("")
    fun maskAny(text: String) = text.map { if (it.isLetterOrDigit()) BLANK else it }.joinToString("")

    class Word(val text: String, val syls: List<Int>, val start: Double?, val end: Double?)

    fun wordsOf(syls: List<Piece>, text: String, start: Double?, end: Double?): List<Word> {
        if (syls.isEmpty()) return text.split(Regex("\\s+")).filter { it.isNotEmpty() }.map { Word(it, emptyList(), start, end) }
        val out = mutableListOf<Word>()
        var t = StringBuilder(); var idx = mutableListOf<Int>(); var s: Double? = null; var e: Double? = null
        for ((i, y) in syls.withIndex()) {
            if (idx.isEmpty()) { s = y.start }
            t.append(y.text); idx.add(i); e = y.end
            if (!y.part) { out.add(Word(t.toString().trim(), idx, s, e)); t = StringBuilder(); idx = mutableListOf() }
        }
        if (idx.isNotEmpty()) out.add(Word(t.toString().trim(), idx, s, e))
        return out
    }

    /** What a line is played as: (syllables, text) of itself, or of its romanisation; null when it is not played. */
    fun typedAs(ln: Row): Pair<List<Piece>, String>? {
        val text = ln.text.trim()
        if (text.isEmpty() || ln.start == null || ln.background) return null
        if (LATIN.matches(text)) return if (fold(text).isNotEmpty()) ln.syls to ln.text else null
        val rom = ln.sylsRoman
        if (rom.isNotEmpty() && rom.all { LATIN.matches(it.text) } && fold(rom.joinToString("") { it.text }).isNotEmpty())
            return rom to ""
        val rt = ln.textRoman.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        if (rt.isNotEmpty() && LATIN.matches(rt) && fold(rt).isNotEmpty()) return emptyList<Piece>() to rt
        return null
    }

    fun lineKey(ln: Row) = "%.3f|%s".format(ln.start ?: 0.0, ln.text)

    /** Best scores per song and mode, in games.json. */
    class Best(private val file: File) {
        private val rows: JSONObject = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
        private fun key(title: String, artist: String) = fold(title) + "|" + fold(artist.split(',')[0])
        fun get(title: String, artist: String, mode: String): Int =
            rows.optJSONObject(key(title, artist))?.optJSONObject(mode)?.optInt("score") ?: 0
        fun put(title: String, artist: String, mode: String, score: Int): Boolean {
            val k = key(title, artist)
            if (k == "|" || score <= get(title, artist, mode)) return false
            val row = rows.optJSONObject(k) ?: JSONObject().also { rows.put(k, it) }
            row.put(mode, JSONObject().put("score", score).put("at", System.currentTimeMillis() / 1000))
            runCatching { val tmp = File(file.path + ".tmp"); tmp.writeText(rows.toString()); tmp.renameTo(file) }
            return true
        }
    }
}

/** One game over one song's lines. The song's place comes in through [at]; typing through [type]. */
class LyricGame(lines: List<Row>, mode: String, seed: Long = System.nanoTime()) {
    val mode = if (mode in Games.MODES) mode else Games.MODES[0]
    val typing = this.mode == "Type along"

    class GRow(val key: String, val start: Double, val end: Double, val words: List<Games.Word>, val gaps: List<Int>,
               val own: String, val mapped: Boolean, val ownSyls: List<Pair<String, Boolean>>) {
        val done = HashMap<Int, String>()
        var closed = false
    }

    val rows = mutableListOf<GRow>()
    var i = 0; private set
    var buf = ""; private set
    var score = 0; private set
    var slips = 0; private set
    var right = 0; private set
    var missed = 0; private set
    var waiting = false; private set
    var over = false; private set
    /** Bumped on every change, for the card to redraw. */
    var gen by mutableIntStateOf(0); private set

    init {
        val rng = java.util.Random(seed)
        for (ln in lines.filter { Games.typedAs(it) != null }.sortedBy { it.start }) {
            val (syls, text) = Games.typedAs(ln)!!
            val mine = syls === ln.syls && text == ln.text
            val words = Games.wordsOf(syls, text, ln.start, ln.end)
            val gaps = if (typing) words.indices.toList() else {
                val can = words.indices.filter { Games.fold(words[it].text).length >= Games.MIN_LETTERS }
                val want = if (can.isNotEmpty() && words.size >= 2)
                    minOf(can.size, maxOf(1, Math.round(words.size * Games.SHARE.getValue(this.mode)).toInt())) else 0
                can.shuffled(rng).take(want).sorted()
            }
            if (gaps.isEmpty()) continue
            val end = (words.mapNotNull { it.end }.maxOrNull()) ?: ln.end ?: ln.start!!
            rows.add(GRow(Games.lineKey(ln), ln.start!!, end, words, gaps,
                own = if (mine) "" else ln.text.trim(), mapped = !mine && syls.isNotEmpty(),
                ownSyls = if (mine) emptyList() else ln.syls.map { it.text to it.part }))
        }
        if (rows.isEmpty()) over = true
    }

    val row: GRow? get() = rows.getOrNull(i)
    fun gap(): Int? { val r = row ?: return null; return r.gaps.firstOrNull { it !in r.done } }
    fun total() = rows.sumOf { it.gaps.size }

    /** The song is at [pos]: rows that ended are closed (their open gaps missed), unless the song can wait. */
    fun at(pos: Double, canWait: Boolean) {
        while (!over) {
            val r = row ?: run { over = true; gen++; return }
            if (pos < r.end + Games.GRACE) return
            if (gap() != null && canWait && !typing) { if (!waiting) { waiting = true; gen++ }; return }
            close(r)
        }
    }

    private fun close(r: GRow) {
        for (g in r.gaps) if (g !in r.done) { r.done[g] = "missed"; missed++ }
        r.closed = true; buf = ""; waiting = false
        next()
    }

    private fun next() { i++; if (i >= rows.size) over = true; gen++ }

    /** The song jumped: play on from the first row not yet ended there. */
    fun seek(pos: Double) {
        buf = ""; waiting = false
        val j = rows.indexOfFirst { it.end > pos && !it.closed }.let { if (it < 0) rows.size else it }
        i = j; over = j >= rows.size; gen++
    }

    /** A typed character: "" (no gap open), "ok", "word", or "slip". */
    fun type(ch: String, pos: Double): String {
        val g = gap()
        val c = Games.fold(ch)
        if (g == null || over) return ""
        if (c.isEmpty()) return "ok"
        val r = row!!
        val target = Games.fold(r.words[g].text)
        if (!target.startsWith(buf + c)) {
            slips++; score = maxOf(0, score - if (!typing) Games.SLIP else 1); gen++
            return "slip"
        }
        buf += c
        if (typing) score += Games.LETTER_POINTS * c.length
        gen++
        if (buf != target) return "ok"
        val inTime = pos <= r.end + Games.GRACE
        r.done[g] = "right"; right++; buf = ""
        if (!typing) score += Games.WORD_POINTS + if (inTime) Games.IN_TIME else 0
        else if (gap() == null && inTime) score += Games.LINE_BONUS
        if (gap() == null && waiting) { r.closed = true; waiting = false; next() }
        return "word"
    }

    /** Give the current word up (shown, no points). */
    fun skip() {
        val g = gap() ?: return
        val r = row ?: return
        r.done[g] = "missed"; missed++; buf = ""
        if (gap() == null && waiting) { r.closed = true; waiting = false; next() }
        gen++
    }

    /** The current row as (text, state): plain, right, missed, open, gap. */
    fun shown(): List<Pair<String, String>> {
        val r = row ?: return emptyList()
        val cur = gap()
        return r.words.mapIndexed { k, w ->
            when {
                k !in r.gaps -> w.text to "plain"
                k in r.done -> w.text to r.done.getValue(k)
                k == cur -> partial(w.text) to "open"
                else -> Games.mask(w.text) to "gap"
            }
        }
    }

    fun ownShown(): String {
        val r = row ?: return ""
        if (r.own.isEmpty()) return ""
        if (typing || !r.mapped || r.ownSyls.size != r.words.sumOf { it.syls.size }) return r.own
        val hide = r.gaps.filter { it !in r.done }.flatMap { r.words[it].syls }.toSet()
        return r.ownSyls.mapIndexed { k, (t, part) -> (if (k in hide) Games.maskAny(t) else t) + if (part) "" else " " }
            .joinToString("").trim()
    }

    private fun partial(text: String): String {
        var n = buf.length
        return buildString {
            for (ch in text) {
                val k = Games.fold(ch.toString()).length
                when {
                    k == 0 -> append(ch)
                    n >= k -> { append(ch); n -= k }
                    else -> { append(Games.BLANK); n = 0 }
                }
            }
        }
    }

    /** The lines with every gap of a Gaps game blanked, for the lyric column. */
    fun masked(lines: List<Row>): List<Row> {
        if (typing) return lines
        val by = rows.associateBy { it.key }
        return lines.map { ln ->
            val r = (if (Games.typedAs(ln) != null) by[Games.lineKey(ln)] else null) ?: return@map ln
            val words = r.words.mapIndexed { k, w -> if (k in r.gaps) Games.mask(w.text) else w.text }
            val hide = r.gaps.flatMap { r.words[it].syls }.toSet()
            if (r.own.isNotEmpty()) {
                if (r.mapped) {
                    val rom = ln.sylsRoman.mapIndexed { k, y -> if (k in hide) y.copy(text = Games.mask(y.text)) else y }
                    val syls = ln.syls.mapIndexed { k, y -> if (k in hide) y.copy(text = Games.maskAny(y.text)) else y }
                    ln.copy(textRoman = words.joinToString(" "), sylsRoman = rom, syls = syls,
                            text = if (syls.isNotEmpty()) syls.joinToString("") { it.text + if (it.part) "" else " " }.trim() else ln.text)
                } else ln.copy(textRoman = words.joinToString(" "), sylsRoman = emptyList())
            } else {
                val syls = ln.syls.mapIndexed { k, y -> if (k in hide) y.copy(text = Games.mask(y.text)) else y }
                ln.copy(text = words.joinToString(" "), syls = syls, textRoman = "", sylsRoman = emptyList())
            }
        }
    }

    fun summary(): String {
        val n = total()
        if (n == 0) return "$mode: no line here to play"
        return "$mode: $right/$n words, $slips slip${if (slips != 1) "s" else ""} · $score points"
    }
}

/**
 * The game's card over the foot of the lyrics: the line with its gaps, the
 * score, and a field the keyboard types into. [pos] is the lyric clock;
 * [playing] whether the song moves; [pause] toggles the player.
 */
@Composable
fun GameCard(game: LyricGame, pos: () -> Double, playing: Boolean, songKey: String, canWait: Boolean,
             pause: () -> Unit, onEnd: (String) -> Unit, modifier: Modifier = Modifier) {
    @Suppress("UNUSED_EXPRESSION") game.gen
    var pausedByUs by remember(game) { mutableStateOf(false) }
    var flash by remember(game) { mutableLongStateOf(0L) }
    val playingNow by rememberUpdatedState(playing)
    // Follow the song: seeks, the end of a row, waiting at a missed gap.
    LaunchedEffect(game) {
        var last = pos()
        val song = songKey
        while (true) {
            delay(50)
            val p = pos()
            if (Math.abs(p - last) > 1.5 && !game.waiting) game.seek(p)
            last = p
            if (playingNow || game.waiting) game.at(p, canWait)
            if (game.waiting && playingNow && !pausedByUs) { pausedByUs = true; pause() }
            else if (!game.waiting && pausedByUs) { pausedByUs = false; if (!playingNow) pause() }
            if (game.over) { onEnd(game.summary()); return@LaunchedEffect }
        }
    }
    LaunchedEffect(songKey) { /* a new song ends the game (keyed by the caller) */ }
    val focus = remember { FocusRequester() }
    LaunchedEffect(game) { runCatching { focus.requestFocus() } }
    val slip = System.currentTimeMillis() - flash < 250
    Column(modifier.padding(horizontal = 14.dp, vertical = 10.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp))
        .background(if (slip) Color(0xEB3C1014) else Color(0xE40C0C10)).padding(horizontal = 18.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        val own = game.ownShown()
        if (own.isNotEmpty()) Text(own, color = Color.White.copy(alpha = 0.55f), fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                                   textAlign = TextAlign.Center)
        val words = game.shown()
        val colour = mapOf("plain" to Color.White.copy(alpha = 0.84f), "right" to Color(0xFF78E696), "missed" to Color(0xFFFF7878),
                           "open" to Color(0xFFFFD65A), "gap" to Color.White.copy(alpha = 0.43f))
        val line: AnnotatedString = buildAnnotatedString {
            words.forEachIndexed { k, (t, s) ->
                if (k > 0) append(" ")
                withStyle(SpanStyle(color = colour.getValue(s))) { append(t) }
            }
            if (words.isEmpty()) withStyle(SpanStyle(color = Color.White.copy(alpha = 0.6f))) { append("…") }
        }
        Text(line, fontSize = 22.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center, lineHeight = 28.sp)
        // The keyboard types into this; what arrives is fed letter by letter and the field emptied.
        var field by remember(game) { mutableStateOf("") }
        BasicTextField(field, { v ->
            if (v.length > field.length) for (ch in v.substring(field.length)) {
                if (game.type(ch.toString(), pos()) == "slip") flash = System.currentTimeMillis()
            }
            field = ""
        }, Modifier.size(1.dp).focusRequester(focus), textStyle = TextStyle(color = Color.Transparent),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false,
                                              keyboardType = KeyboardType.Password, imeAction = ImeAction.None))
        val done = game.rows.sumOf { r -> r.done.values.count { it == "right" } }
        Text("${game.mode} · ${game.score} points · $done/${game.total()} words" +
                 if (game.waiting) " · paused: type the word" else "",
             color = Color.White.copy(alpha = 0.6f), fontSize = 12.5.sp, fontWeight = FontWeight.SemiBold,
             textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Chip("Keyboard") { runCatching { focus.requestFocus() } }
            Chip("Give up word") { game.skip() }
            Chip("End") { onEnd(game.summary()) }
        }
    }
    DisposableEffect(game) { onDispose { if (pausedByUs) pause() } }
}

@Composable
private fun Chip(label: String, onClick: () -> Unit) =
    Box(Modifier.heightIn(min = 32.dp).clip(RoundedCornerShape(9.dp)).background(Color.White.copy(alpha = 0.12f))
        .clickable(onClick = onClick).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Text(label, color = Color.White, fontSize = 13.5.sp, fontWeight = FontWeight.Bold)
    }
