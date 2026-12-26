package lyrics.edit

import kotlinx.serialization.json.*
import lyrics.document.fromBody
import lyrics.document.toBody
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Every op against the desktop: the same document, the same arguments, the
 * same sentence back -- or the same null, which matters as much, because the
 * null is what tells undo that nothing happened.
 */
class OpsTest {

    @Test
    fun everyOpMatchesTheDesktop() {
        if (Goldens.skip("ops.json")) return
        lyrics.document.japaneseReader = lyrics.syllables.DictionaryReader
        val rows = Goldens.load("ops.json").map { it.jsonObject }
        val base = rows.filter { it.str("op") == "_before" }
            .associate { it.str("file") to it["after"]!!.jsonObject }
        val kept = rows.firstOrNull { it.str("op") == "_splits" }
        splits = if (kept == null) Splits() else Splits(
            kept["first"]!!.jsonObject.mapValues { (_, v) -> v.jsonArray.map { it.jsonPrimitive.content } },
            kept["also"]!!.jsonObject.mapValues { (_, v) ->
                v.jsonArray.map { w -> w.jsonArray.map { it.jsonPrimitive.content } } },
        )
        val faults = mutableListOf<String>()
        val seen = sortedSetOf<String>()
        var n = 0
        for (row in rows) {
            val op = row.str("op")
            if (op == "_before" || op == "_splits") continue
            val file = row.str("file")
            val doc = fromBody(base.getValue(file))
            val args = row["args"]!!.jsonObject
            val wantSaid = (row["said"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val got = edit(doc) { run(op, it, args) }
            n++
            seen.add(op)
            val at = "$file $op $args"
            if (got?.said != wantSaid) {
                faults.add("$at: said '${wantSaid}' vs '${got?.said}'")
                continue
            }
            if (got != null) {
                val diff = jsonDiff(row["after"]!!, toBody(got.doc), "")
                if (diff != null) faults.add("$at: $diff")
            }
        }
        println("  ops: $n case(s), ${seen.size} op(s), ${faults.size} fault(s)")
        faults.take(25).forEach { println("    $it") }
        assertEquals(0, faults.size, "the ops disagree with the desktop")
    }

    private var splits = Splits()

    private fun run(op: String, d: WDoc, a: JsonObject): String? {
        fun i(k: String) = a[k]!!.jsonPrimitive.int
        fun iOr(k: String, dflt: Int?) = a[k]?.jsonPrimitive?.intOrNull ?: dflt
        fun dbl(k: String) = a[k]?.jsonPrimitive?.doubleOrNull
        fun s(k: String) = a[k]?.jsonPrimitive?.content
        fun ints(k: String) = a[k]?.jsonArray?.map { it.jsonPrimitive.int }
        fun rows(k: String) = a[k]!!.jsonArray.map {
            if (it is JsonArray) Row(it[0].jsonPrimitive.int, it[1].jsonPrimitive.int)
            else Row(it.jsonPrimitive.int)
        }
        fun picks(k: String) = a[k]!!.jsonArray.map {
            val p = it.jsonArray
            Pick(p[0].jsonPrimitive.int, p[1].jsonPrimitive.int, p[2].jsonPrimitive.int)
        }
        return when (op) {
            "split_word" -> Ops.splitWord(d, i("idx"), i("voice"), i("syl"), i("cut"))
            "split_at" -> Ops.splitAt(d, i("idx"), i("voice"), i("syl"), ints("cuts")!!)
            "syllabify" -> Ops.syllabify(d, i("idx"), i("voice"), ints("words"),
                splits = splits, resplit = a["resplit"]?.jsonPrimitive?.boolean ?: false)
            "merge_syllables" -> Ops.mergeSyllables(d, i("idx"), i("voice"), i("lo"), i("hi"))
            "absorb_marks" -> Ops.absorbMarks(d, ints("indices"))
            "join_words" -> Ops.joinWords(d, i("idx"), i("voice"), i("word"))
            "join_run" -> Ops.joinRun(d, picks("picks"))
            "join_as_one" -> Ops.joinAsOne(d, i("idx"), i("voice"), i("word"))
            "join_run_as_one" -> Ops.joinRunAsOne(d, picks("picks"))
            "break_words" -> Ops.breakWords(d, picks("picks"))
            "merge_words" -> Ops.mergeWords(d, picks("picks"))
            "end_word" -> Ops.endWord(d, i("idx"), i("voice"), i("syl"))
            "set_text" -> Ops.setText(d, i("idx"), i("voice"), i("syl"), s("text")!!)
            "split_line" -> Ops.splitLine(d, i("idx"), i("word"))
            "merge_lines" -> Ops.mergeLines(d, i("idx"), iOr("count", 2)!!)
            "duplicate_lines" -> Ops.duplicateLines(d, ints("indices")!!)
            "duplicate_rows" -> Ops.duplicateRows(d, rows("rows"))
            "delete_rows" -> Ops.deleteRows(d, rows("rows"))
            "delete_lines" -> Ops.deleteLines(d, ints("indices")!!)
            "insert_line" -> Ops.insertLine(d, i("at"), s("text") ?: "")
            "insert_adlib" -> Ops.insertAdlib(d, i("line"), s("text") ?: "")
            "move_lines" -> Ops.moveLines(d, ints("indices")!!, i("delta"))
            "set_agent" -> Ops.setAgent(d, ints("indices")!!, s("agent")!!)
            "swap_agents" -> Ops.swapAgents(d, ints("indices"))
            "to_background" -> Ops.toBackground(d, i("idx"), i("lo"), i("hi"))
            "to_lead" -> Ops.toLead(d, i("idx"), i("which"))
            "set_time" -> Ops.setTime(d, i("idx"), i("voice"), i("syl"), dbl("start"), dbl("end"))
            "sweep" -> Ops.sweep(d, i("idx"), i("voice"), i("frm"), i("to"), dbl("t_from")!!, dbl("t_to")!!)
            "untime" -> Ops.untime(d, i("idx"), i("voice"), ints("syls")!!)
            "shift" -> Ops.shift(d, rows("indices"), dbl("delta")!!)
            "spread" -> Ops.spread(d, i("idx"), iOr("voice", 0)!!)
            "clear_times" -> Ops.clearTimes(d, rows("indices"))
            "snap_line_ends" -> Ops.snapLineEnds(d)
            "insert_syllable" -> Ops.insertSyllable(d, i("idx"), i("voice"), i("at"), s("text") ?: "word")
            "delete_syllables" -> Ops.deleteSyllables(d, i("idx"), i("voice"), i("lo"), i("hi"))
            "move_word" -> Ops.moveWord(d, i("idx"), i("voice"), i("word"), i("delta"))
            "reorder_lines" -> Ops.reorderLines(d, ints("indices")!!, i("to"))
            "move_backing" -> Ops.moveBacking(d, i("line"), i("voice"), i("to_line"), iOr("at", null))
            "split_off_backing" -> Ops.splitOffBacking(d, i("line"), i("voice"))
            "adlib_to_line" -> Ops.adlibToLine(d, i("line"), i("voice"))
            "split_backing_on" -> Ops.splitBackingOn(d, i("line"), i("voice"), s("sep") ?: ";")
            "to_backing" -> Ops.toBacking(d, i("line"), i("voice"), i("to_line"))
            "spread_rows" -> Ops.spreadRows(d, rows("rows"))
            "merge_runs" -> Ops.mergeRuns(d, ints("lines")!!)
            "move_rows" -> Ops.moveRows(d, rows("rows"), i("delta"))
            "adlibs_to_lines" -> Ops.adlibsToLines(d, rows("rows"))
            "split_off_backings" -> Ops.splitOffBackings(d, rows("rows"))
            "split_backings_on" -> Ops.splitBackingsOn(d, rows("rows"), s("sep") ?: ";")
            "lines_to_backing" -> Ops.linesToBacking(d, rows("lines"), i("delta"))
            "to_leads" -> Ops.toLeads(d, rows("lines"))
            "delete_words" -> Ops.deleteWords(d, picks("picks"))
            "move_words" -> Ops.moveWords(d, picks("picks"), i("to_line"), i("to_voice"), i("at"))
            "fill_gaps" -> Ops.fillGaps(d, rows("indices"))
            else -> error("no port of $op")
        }
    }
}

private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.content ?: ""

/** Structural JSON equality where 12 and 12.0 are the same number. */
internal fun jsonDiff(a: JsonElement, b: JsonElement, at: String): String? {
    if (a is JsonObject && b is JsonObject) {
        if (a.keys != b.keys) return "$at keys ${a.keys} vs ${b.keys}"
        for (k in a.keys) jsonDiff(a[k]!!, b[k]!!, "$at.$k")?.let { return it }
        return null
    }
    if (a is JsonArray && b is JsonArray) {
        if (a.size != b.size) return "$at size ${a.size} vs ${b.size}"
        for (i in a.indices) jsonDiff(a[i], b[i], "$at[$i]")?.let { return it }
        return null
    }
    if (a is JsonPrimitive && b is JsonPrimitive) {
        val x = a.doubleOrNull; val y = b.doubleOrNull
        if (!a.isString && !b.isString && x != null && y != null)
            return if (Math.abs(x - y) < 1e-9) null else "$at $x vs $y"
        return if (a.content == b.content && a.isString == b.isString) null else "$at $a vs $b"
    }
    return if (a == b) null else "$at $a vs $b"
}
