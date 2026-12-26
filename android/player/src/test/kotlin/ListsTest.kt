import lyrics.player.*
import kotlin.test.*

/** The desktop's `library.py` answers, recorded 2026-12-23. */
class ListsTest {
    @Test fun keys() {
        for ((names, want) in listOf(
            ("Vämpp (feat. X) [Live]" to "Foo, Bar") to "vampp|foo",
            ("Isn’t It - Remastered 2011" to "The Band") to "isnt it|the band",
            ("Song - Live at Y" to "A") to "song|a",
            ("Tokyo – Live" to "B") to "tokyo live|b",
            ("夜に駆ける" to "YOASOBI") to "夜に駆ける|yoasobi",
            ("Song (Part 2)" to "Björk & Co") to "song|bjork co",
            ("Straße" to "ẞx") to "straße|ßx",
            ("a_b-c" to "É,F") to "a_b c|e",
            ("(Intro)" to "Q") to "|q",
            ("Song -  from the film" to "Z") to "song|z",
            ("  spaced   out " to "  W ") to "spaced out|w",
        )) assertEquals(want, Lists.songKey(names.first, names.second), names.first)
    }

    @Test fun moves() {
        val six = "012345".toList()
        for ((m, want) in listOf((0 to 3) to "123045", (3 to 0) to "301245", (5 to 9) to "012345", (2 to 2) to "012345"))
            assertEquals(want, Lists.move(six, m.first, m.second).joinToString(""))
    }

    @Test fun addsOnce() {
        val one = ListSong("Song", "A"); val two = ListSong("Other", "A")
        val all = listOf(OwnList("x", "Mine", 0, listOf(one)), OwnList("y", "Else", 0, emptyList()))
        val (now, n) = Lists.add(all, "x", listOf(ListSong("SONG (Live)", "A, B"), two, ListSong("other", "a")))
        assertEquals(1, n)
        assertEquals(listOf("Song", "Other"), now[0].songs.map { it.title })
        assertSame(all[1], now[1])
        assertEquals("Mine", Lists.rename(now, "x", "  ")[0].name)
        assertEquals("New", Lists.rename(now, "x", " New ")[0].name)
        assertEquals(0, Lists.add(all, "gone", listOf(two)).second)
    }
}
