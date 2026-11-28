package lyrics.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import lyrics.document.fromBody
import lyrics.document.parseTtml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The TTML reader on Android's own XML stack.
 *
 * It agrees with the desktop on 59 documents when run on the JVM, which says
 * nothing about Android: the platform ships its own XML implementation, the
 * way it ships its own regex engine, and that difference has already produced
 * an app that closed the instant it opened.
 */
@RunWith(AndroidJUnit4::class)
class TtmlOnDeviceTest {

    @Test fun readsTheBundledFileTheSameWayHere() {
        // The test's OWN assets, not the app's: the app ships no lyric of its
        // own any more. A bundled song stood in for the real one on screen,
        // which reads as a song the listener did not ask for.
        val ctx = InstrumentationRegistry.getInstrumentation().context
        val xml = ctx.assets.open("sample.ttml").bufferedReader().use { it.readText() }

        val body = parseTtml(xml)
        assertNotNull("the bundled TTML did not parse on Android", body)

        // Every number here is the desktop's own answer for this file, taken
        // from `editor.model.from_body` rather than read off a screen. The
        // first draft of this test carried a start time invented from a
        // screenshot and failed against a port that was right.
        val doc = fromBody(body)
        assertEquals("line count differs from the desktop's answer", 5, doc.lines.size)
        assertEquals("timed line count differs", 5, doc.timedLines())
        assertEquals(23.9, doc.duration(), 0.001)

        val first = doc.lines.first()
        assertEquals("Nothing is playing on this phone", first.text())
        assertEquals(1.0, first.span().first!!, 0.001)
        assertEquals(4.6, first.span().second!!, 0.001)

        // The apostrophe is the interesting one: it arrives as its own span
        // and has to stay glued to the word it belongs to.
        val second = doc.lines[1]
        assertTrue("word splitting lost the apostrophe",
                   second.lead.words().any { second.lead.wordText(it).contains("I'll") })
    }
}
