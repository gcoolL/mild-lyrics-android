package lyrics.syllables

import kotlinx.serialization.json.*
import java.io.File

/**
 * The fixtures `android/tools/dump_goldens.py` wrote, read back.
 *
 * They are not in git -- they are 60 MB of the reader's own cached lyrics --
 * so a checkout without them skips rather than fails, and says how to make
 * them. A test that fails because a fixture is missing teaches nothing.
 */
object Goldens {
    private val root = File("src/test/resources/goldens")

    fun have(name: String): Boolean = File(root, name).isFile

    fun load(name: String): JsonArray =
        Json.parseToJsonElement(File(root, name).readText()).jsonArray

    fun skip(name: String): Boolean {
        if (have(name)) return false
        println("  -- no $name; run `python3 android/tools/dump_goldens.py` to make it")
        return true
    }
}

fun JsonElement.str(key: String): String =
    jsonObject[key]?.jsonPrimitive?.content ?: ""
