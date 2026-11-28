package lyrics.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * A recap of a month or a year -- the desktop's Stats ▸ Recap: minutes,
 * plays, songs, artists, days, the top five artists and songs, the biggest
 * day, the longest streak, the peak hour, new artists and the most skipped;
 * with "Save image". Read from every player the app has followed (Heard), and
 * this phone's own player for skips.
 */
object Recap {
    class Period(val label: String, val from: Long, val until: Long)

    class Figures(
        val minutes: Int, val plays: Int, val songs: Int, val artists: Int, val days: Int,
        val topSongs: List<Pair<Heard.Row, Int>>, val topArtists: List<Pair<String, Int>>,
        val topDay: Pair<String, Int>?, val streak: Int, val peakHour: Int?,
        val newArtists: List<String>, val newCount: Int, val skipped: Pair<String, Int>?,
    )

    /** This month and the three before it, then each year the log reaches. */
    fun periods(rows: List<Heard.Row>, now: Long = System.currentTimeMillis()): List<Period> {
        if (rows.isEmpty()) return emptyList()
        val first = rows.minOf { it.at }
        val out = mutableListOf<Period>()
        val c = Calendar.getInstance().apply { timeInMillis = now; set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        val month = SimpleDateFormat("MMMM yyyy", Locale.getDefault())
        repeat(4) {
            val a = c.timeInMillis
            val b = (c.clone() as Calendar).apply { add(Calendar.MONTH, 1) }.timeInMillis
            if (b <= first) return@repeat
            out.add(Period(month.format(a), a, b))
            c.add(Calendar.MONTH, -1)
        }
        val thisYear = Calendar.getInstance().get(Calendar.YEAR)
        val firstYear = Calendar.getInstance().apply { timeInMillis = first }.get(Calendar.YEAR)
        for (y in thisYear downTo firstYear) {
            val a = Calendar.getInstance().apply { clear(); set(y, 0, 1) }.timeInMillis
            val b = Calendar.getInstance().apply { clear(); set(y + 1, 0, 1) }.timeInMillis
            out.add(Period(y.toString(), a, b))
        }
        return out
    }

    private fun lead(artist: String) = artist.split(Regex(",| & | feat\\.? | ft\\.? | x ", RegexOption.IGNORE_CASE))
        .firstOrNull()?.trim().orEmpty()

    fun figures(rows: List<Heard.Row>, p: Period, skips: List<Pair<String, Long>>): Figures {
        val day = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val mine = rows.filter { it.at in p.from until p.until }
        fun key(r: Heard.Row) = (r.title + "\u0001" + r.artist).lowercase()
        val songs = LinkedHashMap<String, Int>(); val last = HashMap<String, Heard.Row>()
        val artists = LinkedHashMap<String, Int>()
        val days = HashMap<String, Double>(); val hours = DoubleArray(24)
        var secs = 0.0
        for (r in mine) {
            val s = if (r.length > 0) r.length else 180.0
            secs += s
            days[day.format(r.at)] = (days[day.format(r.at)] ?: 0.0) + s
            hours[Calendar.getInstance().apply { timeInMillis = r.at }.get(Calendar.HOUR_OF_DAY)] += s
            songs[key(r)] = (songs[key(r)] ?: 0) + 1; last[key(r)] = r
            val a = lead(r.artist)
            if (a.isNotEmpty()) artists[a] = (artists[a] ?: 0) + 1
        }
        val before = rows.filter { it.at < p.from }.map { lead(it.artist).lowercase() }.toSet()
        val found = artists.keys.filter { it.lowercase() !in before }
        var streak = 0; var best = 0; var prev: Long? = null
        for (d in mine.map { day.format(it.at) }.toSortedSet()) {
            val t = day.parse(d)!!.time
            streak = if (prev != null && t - prev in 1 until (86_400_000 * 1.5).toLong()) streak + 1 else 1
            best = maxOf(best, streak); prev = t
        }
        val skipCount = skips.filter { it.second in p.from until p.until }.groupingBy { it.first }.eachCount()
            .maxByOrNull { it.value }?.takeIf { it.value >= 3 }?.toPair()
        val topDay = days.maxByOrNull { it.value }?.let { (d, s) ->
            SimpleDateFormat("EEEE d MMMM", Locale.getDefault()).format(day.parse(d)!!) to (s / 60).toInt() }
        return Figures((secs / 60).toInt(), mine.size, songs.size, artists.size, days.size,
            songs.entries.sortedByDescending { it.value }.take(5).map { last.getValue(it.key) to it.value },
            artists.entries.sortedByDescending { it.value }.take(5).map { it.key to it.value },
            topDay, best, if (hours.any { it > 0 }) hours.indices.maxBy { hours[it] } else null,
            found.sortedByDescending { artists[it] ?: 0 }.take(3), found.size, skipCount)
    }

    /** The recap as a picture to share: 1080 wide. */
    fun image(p: Period, f: Figures): Bitmap {
        val w = 1080; val h = 1500
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(0xFF101018.toInt())
        val g = Paint().apply { shader = android.graphics.LinearGradient(0f, 0f, w.toFloat(), h.toFloat(),
            0x66E0457B, 0x334A6CF7, android.graphics.Shader.TileMode.CLAMP) }
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), g)
        fun paint(size: Float, weight: Int, alpha: Int = 255) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(alpha, 255, 255, 255); textSize = size; typeface = lyrics.viewer.Fonts.face(weight) }
        var y = 140f
        c.drawText("Mild Lyrics recap", 80f, y, paint(40f, 700, 170)); y += 100f
        c.drawText(p.label, 80f, y, paint(84f, 900)); y += 120f
        c.drawText("${f.minutes} minutes  ·  ${f.plays} plays", 80f, y, paint(52f, 800)); y += 70f
        c.drawText("${f.songs} songs  ·  ${f.artists} artists  ·  ${f.days} days", 80f, y, paint(40f, 600, 200)); y += 110f
        c.drawText("TOP ARTISTS", 80f, y, paint(32f, 800, 150)); y += 60f
        for ((i, a) in f.topArtists.withIndex()) { c.drawText("${i + 1}  ${a.first}", 80f, y, paint(46f, 700)); y += 62f }
        y += 40f
        c.drawText("TOP SONGS", 80f, y, paint(32f, 800, 150)); y += 60f
        for ((i, s) in f.topSongs.withIndex()) {
            c.drawText("${i + 1}  ${s.first.title}".take(34), 80f, y, paint(44f, 700))
            c.drawText(s.first.artist.take(40), 128f, y + 44f, paint(32f, 500, 170)); y += 100f
        }
        return bmp
    }

    fun share(ctx: Context, bmp: Bitmap, label: String) {
        val dir = File(ctx.cacheDir, "shared").apply { mkdirs() }
        val f = File(dir, "recap.png")
        f.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", f)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "image/png"; putExtra(Intent.EXTRA_STREAM, uri); putExtra(Intent.EXTRA_TEXT, "My $label in music")
            clipData = ClipData.newRawUri("", uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        ctx.startActivity(Intent.createChooser(send, "Save or share the recap").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
}

/** Library ▸ Your listening: the recap of a month or a year. */
@Composable
fun StatsPage(queue: Queue) {
    val ctx = LocalContext.current
    val heard = remember { Heard.get(ctx) }
    val rows = remember(heard.version) { heard.all() }
    val periods = remember(rows) { Recap.periods(rows) }
    var at by remember { mutableIntStateOf(0) }
    val p = periods.getOrNull(at)
    val skips = remember { queue.plays().filter { it.skipped }.mapNotNull { pl ->
        queue.byIds(listOf(pl.trackId)).firstOrNull()?.let { it.title to (pl.at * 1000).toLong() } } }
    val f = remember(p, rows) { p?.let { Recap.figures(rows, it, skips) } }
    FadingColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), contentPadding = PaddingValues(bottom = 140.dp)) {
        item {
            Text("Your listening", color = Mild.t, fontSize = 28.sp, fontWeight = FontWeight.Black, modifier = Modifier.padding(start = 4.dp))
            if (p == null) Text("Play something, in any app, and it is counted here.", color = Mild.t(0.55f), fontSize = 14.sp,
                                modifier = Modifier.padding(4.dp, 10.dp))
        }
        if (p != null && f != null) {
            item {
                LazyRow(Modifier.padding(vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(periods.indices.toList()) { i ->
                        val on = i == at
                        Box(Modifier.heightIn(min = 32.dp).clip(RoundedCornerShape(16.dp)).background(if (on) Mild.t else Mild.t(0.10f))
                            .clickable { at = i }.padding(horizontal = 14.dp), contentAlignment = Alignment.Center) {
                            Text(periods[i].label, color = if (on) Mild.on else Mild.t, fontSize = 14.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
            item {
                Panel {
                    Column(Modifier.padding(16.dp)) {
                        Text("${f.minutes} minutes", color = Mild.t, fontSize = 30.sp, fontWeight = FontWeight.Black)
                        Text("${f.plays} plays · ${f.songs} songs · ${f.artists} artists · ${f.days} days", color = Mild.t(0.62f),
                             fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Spacer(Modifier.height(10.dp))
                        f.topDay?.let { Fact("Biggest day", "${it.first} · ${it.second} min") }
                        if (f.streak > 1) Fact("Longest streak", "${f.streak} days in a row")
                        f.peakHour?.let { Fact("Peak hour", "%02d:00".format(it)) }
                        if (f.newCount > 0) Fact("New artists", "${f.newCount}" + if (f.newArtists.isNotEmpty()) " · " + f.newArtists.joinToString(", ") else "")
                        f.skipped?.let { Fact("Most skipped", "${it.first} · ${it.second}×") }
                    }
                }
            }
            if (f.topArtists.isNotEmpty()) item { Head("Top artists") }
            items(f.topArtists.size) { i -> val (a, n) = f.topArtists[i]
                Line2("${i + 1}", a, "$n plays") }
            if (f.topSongs.isNotEmpty()) item { Head("Top songs") }
            items(f.topSongs.size) { i -> val (r, n) = f.topSongs[i]
                Line2("${i + 1}", r.title + " — " + r.artist, "$n×") }
            item {
                Box(Modifier.padding(top = 18.dp)) {
                    SmallButton("Save image", primary = true, icon = Icons.download) { Recap.share(ctx, Recap.image(p, f), p.label) }
                }
            }
        }
    }
}

@Composable
private fun Fact(label: String, value: String) = Row(Modifier.padding(vertical = 3.dp)) {
    Text(label, color = Mild.t(0.55f), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.width(130.dp))
    Text(value, color = Mild.t, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
private fun Head(text: String) = Text(text.uppercase(), color = Mild.t(0.45f), fontSize = 11.5.sp, fontWeight = FontWeight.Bold,
    letterSpacing = 1.sp, modifier = Modifier.padding(start = 4.dp, top = 20.dp, bottom = 4.dp))

@Composable
private fun Line2(lead: String, text: String, tail: String) = Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 7.dp),
    verticalAlignment = Alignment.CenterVertically) {
    Text(lead, color = Mild.t(0.5f), fontSize = 14.sp, fontWeight = FontWeight.Bold, modifier = Modifier.width(26.dp))
    Text(text, color = Mild.t, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
         modifier = Modifier.weight(1f))
    Text(tail, color = Mild.t(0.62f), fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
}
