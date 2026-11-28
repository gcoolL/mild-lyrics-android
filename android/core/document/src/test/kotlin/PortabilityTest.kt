package lyrics.document

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Regexes that the JVM accepts and Android does not.
 *
 * Android's `java.util.regex` is backed by ICU, not by the JDK's own engine,
 * and the two do not accept the same patterns. A pattern using a JDK-only
 * construct compiles here, passes every golden check here, and then throws
 * `PatternSyntaxException` on the phone -- at class-init time, so the app
 * closes the instant it opens with nothing on screen.
 *
 * That already happened once, to `(?U)`, and the unit tests could not have
 * caught it: they do not run on Android. Until there is a device or emulator
 * in the loop this reads the source instead, which is blunt but catches the
 * whole family.
 */
class PortabilityTest {

    /** Constructs the JDK has and ICU does not. */
    private val jdkOnly = listOf(
        "(?U)" to "the UNICODE_CHARACTER_CLASS flag; write the class out instead",
        "(?-U)" to "the UNICODE_CHARACTER_CLASS flag",
        "\\p{Java" to "java.lang.Character predicates",
        "\\p{Is" to "JDK script/binary names; ICU spells them differently",
        "\\h" to "horizontal whitespace; write the class out",
        "\\v" to "vertical whitespace; write the class out",
        "\\R" to "any line break; write the class out",
    )

    @Test
    fun noJdkOnlyRegexConstructs() {
        val src = File("src/main/kotlin")
        val files = src.walkTopDown().filter { it.extension == "kt" }.toList()
        // A guard that silently checks nothing is worse than no guard.
        assert(files.isNotEmpty()) { "no sources found under $src" }

        val faults = mutableListOf<String>()
        for (file in files) {
            file.readLines().forEachIndexed { n, line ->
                if (!line.contains("Regex(") && !line.contains("toRegex")) return@forEachIndexed
                for ((bad, why) in jdkOnly) {
                    if (line.contains(bad)) {
                        faults.add("${file.name}:${n + 1} uses $bad -- $why")
                    }
                }
            }
        }
        println("  portability: ${files.size} file(s), ${faults.size} fault(s)")
        faults.forEach { println("    $it") }
        assertEquals(0, faults.size,
            "these compile on the JVM and throw on Android")
    }

    /** Every pattern in the module at least compiles. */
    @Test
    fun everyPatternCompiles() {
        // Touching the file's initialiser is what blew up on the phone: the
        // patterns are top-level vals, so the first call into the file
        // compiles all of them at once.
        unzwsp("a${ZWSP}b", true)
        wordsIn("a b")
        isTail("?")
        isHead("«")
        trim(" x ")
        wordEnds("a ", "b")
    }
}
