package lyrics.app

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The licences on a phone: paragraphs joined, every word kept. */
class ReflowTest {
    private fun file(name: String) = listOf("../../$name", "../$name", name).map(::File).first { it.isFile }.readText()
    private fun words(s: String) = s.lines().map { it.trim().removePrefix("## ") }.joinToString(" ").split(Regex("\\s+")).filter { it.isNotEmpty() }

    @Test fun joinsWhatWasWrappedForATerminal() = assertEquals(
        "One line of it, wrapped, and its end.\n\nAnother.",
        reflowed("  One line of it,\nwrapped, and\nits end.\n\n\n  Another."))

    @Test fun keepsListsLinksAndCopyrightLinesApart() = assertEquals(
        "### spr\n\n<https://github.com/Fraktality/spr>\nCopyright (c) 2023 Fractality.\nLicensed under the MIT License.\n\n- one thing, which goes on\n- another",
        reflowed("### spr\n\n<https://github.com/Fraktality/spr>\nCopyright (c) 2023 Fractality.\nLicensed under the MIT License.\n\n- one thing,\n  which goes on\n- another"))

    @Test fun headingsOfThePlainLicenceAreHeadings() = assertEquals(
        "## Preamble\n\n## 0. Definitions.\n\nThis License refers to version 3.",
        reflowed("                            Preamble\n\n  0. Definitions.\n\n  This License\nrefers to version 3."))

    @Test fun notAWordOfTheRealFilesIsLost() {
        for (name in listOf("LICENSE", "THIRD_PARTY_NOTICES.md")) {
            val was = file(name)
            assertEquals(words(was), words(reflowed(was)), name)
        }
        // The licence's paragraphs are whole: hardly a line ends in the middle of one.
        val lines = reflowed(file("LICENSE")).lines().filter { it.length > 40 }
        assertTrue(lines.count { !it.trim().endsWith(".") && !it.trim().endsWith(";") && !it.trim().endsWith(":") } < 25)
    }

    /** What the text shows, line by line: a paragraph of its own starts a line. */
    private fun shown(md: String): String {
        val t = rendered(md)
        var out = ""
        var at = 0
        for (p in t.paragraphStyles) {
            if (p.start > at) out += t.text.substring(at, p.start) + "|"
            out += t.text.substring(p.start, p.end) + "|"
            at = p.end
        }
        return (out + t.text.substring(at)).trimEnd('|')
    }

    @Test fun aListsEntriesStandAlone() {
        assertEquals("New\n|•  one|•  two|\nFixes\n|•  three", shown("## New\n\n- **one**\n- two\n\n## Fixes\n\n- three"))
        assertEquals("•  one| |•  two", shown("- one\n\n- two"))
        assertEquals("a\n—\nb", shown("a\n---\nb"))
        assertEquals("a\n\nb", shown("a\n\nb"))
    }
}
