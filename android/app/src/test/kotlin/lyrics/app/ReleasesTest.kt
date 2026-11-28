package lyrics.app

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ReleasesTest {

    @Test fun parsesAsTheDesktopDoes() {
        assertEquals(listOf(1, 0, 4), Releases.parse("v1.0.4"))
        assertEquals(listOf(1, 1, 0, 1), Releases.parse("1.1.01"))
        assertEquals(listOf(0), Releases.parse("nightly"))
        assertEquals(listOf(1, 2, 3, 4), Releases.parse("1.2.3.4.5"))
    }

    @Test fun ordersAsPythonTuples() {
        assertTrue(Releases.newer("v1.0.1", "1.0.0"))
        assertTrue(Releases.newer("1.0.0.1", "1.0.0"))           // a prefix sorts first
        assertTrue(Releases.newer("1.1.01", "1.1.0"))
        assertTrue(Releases.newer("1.1.1", "1.1.01"))
        assertFalse(Releases.newer("1.0.0", "v1.0.0"))
        assertFalse(Releases.newer("0.9.9", "1.0.0"))
        assertFalse(Releases.newer("garbage", "1.0.0"))
    }

    private val latest = """
        {"tag_name":"v1.0.1","name":"Mild Lyrics 1.0.1","body":"Fixes <b>things</b><br>and more","draft":false,
         "assets":[{"name":"notes.txt","browser_download_url":"https://x/notes.txt","size":5},
                   {"name":"mild-lyrics-1.0.1.apk","browser_download_url":"https://x/a.apk","size":1234}]}"""

    @Test fun readsTheLatestRelease() {
        val r = Releases.latest(latest)!!
        assertEquals("v1.0.1", r.tag); assertEquals("1.0.1", r.shown)
        assertEquals("Mild Lyrics 1.0.1", r.name)
        assertEquals("https://x/a.apk", r.apk); assertEquals(1234L, r.size)
        assertNull(Releases.latest("""{"message":"Not Found"}"""))
        assertNull(Releases.latest("not json"))
        assertEquals("", Releases.latest("""{"tag_name":"v2","assets":[]}""")!!.apk)
    }

    @Test fun listsTheChangesBetweenTwoVersions() {
        val all = """[{"tag_name":"v1.0.3"},{"tag_name":"v1.0.1","name":"one"},{"tag_name":"v1.0.4","draft":true},
                      {"tag_name":"v1.0.2"},{"tag_name":"v1.0.0"},{"name":"no tag"}]"""
        assertEquals(listOf("v1.0.3", "v1.0.2", "v1.0.1"),
                     Releases.changesBetween(all, "1.0.0", "1.0.3").map { it.tag })
        assertEquals(listOf("v1.0.2"), Releases.changesBetween(all, "1.0.1", "1.0.2").map { it.tag })
        assertEquals(emptyList(), Releases.changesBetween("{}", "1.0.0", "2.0.0"))
    }

    @Test fun turnsTagsIntoMarkdown() {
        assertEquals("Fixes **things**\nand more", Releases.markdown("Fixes <b>things</b><br>and more"))
        assertEquals("a  b", Releases.markdown("a <!-- hidden --> b"))
        assertEquals("x <weird> y", Releases.markdown("x <weird> y"))
        assertEquals("keep `<b>` here", Releases.markdown("keep `<b>` here"))
        assertEquals("\n\nin\n\n", Releases.markdown("<details>in</details>"))
        assertEquals("tiny", Releases.markdown("<small>tiny</small>"))
    }
}
