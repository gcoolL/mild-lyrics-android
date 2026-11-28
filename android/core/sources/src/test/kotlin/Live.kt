package lyrics.sources

import kotlinx.serialization.json.*
import java.io.File
import java.util.Base64

/**
 * The real exchanges, taped once and replayed here.
 *
 * `android/tools/dump_goldens.py --only live` asks every provider for real and
 * writes down what came back, request by request. These tests replay that tape
 * rather than reaching out, so the port is checked against what the servers
 * actually send -- in the shapes they actually send it, including the ones no
 * invented fixture would have thought of -- without either side depending on a
 * server being up today, or on it saying the same thing twice.
 */
object Live {

    private val file = File("src/test/resources/goldens/live.json")

    fun have(): Boolean = file.isFile

    fun rows(provider: String): List<JsonObject> {
        if (!have()) return emptyList()
        return Json.parseToJsonElement(file.readText()).jsonArray
            .map { it.jsonObject }
            .filter { it["provider"]!!.jsonPrimitive.content == provider }
    }

    fun skip(provider: String): Boolean {
        if (have()) return false
        println("  -- no live.json; run `python3 android/tools/dump_goldens.py --only live`")
        return true
    }

    fun track(row: JsonObject): Track {
        val m = row["meta"]!!.jsonObject
        fun s(k: String) = (m[k] as? JsonPrimitive)?.content ?: ""
        return Track(s("title"), s("artist"), s("album"),
                     (m["length"] as? JsonPrimitive)?.doubleOrNull ?: 0.0)
    }

    /** What the servers said, keyed by the exact URL that was asked. */
    class Tape(row: JsonObject) : Http {
        private val answers: Map<String, ByteArray?> =
            row["exchange"]!!.jsonObject.mapValues { (_, v) ->
                (v as? JsonPrimitive)?.takeIf { it !is JsonNull }
                    ?.let { Base64.getDecoder().decode(it.content) }
            }
        val asked = mutableListOf<String>()
        val missed = mutableListOf<String>()

        override fun get(url: String, accept: String, headers: Map<String, String>): ByteArray? {
            asked.add(url)
            if (url in answers) return answers[url]
            // A URL the desktop never asked for is worth naming: it means the
            // port is asking a different question, which is a difference in
            // behaviour even when the final document happens to match.
            missed.add(url)
            return null
        }
    }
}
