package lyrics.player

import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** Songs that are on the phone more than once: the desktop's `file_care.py`. */
object Twice {
    /** Two copies of a song are this alike in length, ms. */
    private const val NEAR_MS = 2500
    private val marks = Regex("\\p{M}+")
    private val quotes = Regex("['’‘ʼ`]")
    private val word = Regex("[\\p{L}\\p{N}_]+")

    /** A name to compare by: case, accents and punctuation gone; "(live)" stays, that is another song. */
    fun words(s: String): String =
        word.findAll(quotes.replace(marks.replace(java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFKD), ""), "")).joinToString(" ") { it.value }

    private fun who(t: Track) = words(t.artist.takeIf { it != "<unknown>" }.orEmpty().substringBefore(","))

    /**
     * Groups of files that are one song: the same title and first artist, as long as each other (to a
     * tenth of a second where no artist is known: "Track 1" is many songs).
     */
    fun of(rows: List<Track>): List<List<Track>> {
        val out = mutableListOf<List<Track>>()
        for (same in rows.filter { it.path.isNotEmpty() && words(it.title).isNotEmpty() }.groupBy { words(it.title) to who(it) }.values) {
            if (same.size < 2) continue
            val got = same.sortedBy { it.length }
            var run = mutableListOf(got[0])
            for (t in got.drop(1)) {
                val far = Math.round((t.length - run.last().length) * 1000) > if (who(t).isNotEmpty()) NEAR_MS else 100
                if (far) { out += run; run = mutableListOf() }
                run += t
            }
            out += run
        }
        return out.filter { it.size > 1 }.sortedWith(compareBy({ who(it[0]) }, { words(it[0].title) }))
    }

    /** A file's fingerprint: its size, start, middle and end. */
    private fun look(f: File): String = RandomAccessFile(f, "r").use { r ->
        val size = r.length()
        val h = MessageDigest.getInstance("SHA-1").apply { update(size.toString().toByteArray()) }
        val b = ByteArray(65536)
        for (at in listOf(0L, maxOf(0L, size / 2), maxOf(0L, size - 65536))) { r.seek(at); val n = r.read(b); if (n > 0) h.update(b, 0, n) }
        h.digest().joinToString("") { "%02x".format(it) }
    }

    /** Whether they are all copies of one file, whatever they are called. Blocking. */
    fun sameFile(rows: List<Track>): Boolean = runCatching {
        val files = rows.map { File(it.path) }
        files.map { it.length() }.distinct().size == 1 && files.map(::look).distinct().size == 1
    }.getOrDefault(false)
}
