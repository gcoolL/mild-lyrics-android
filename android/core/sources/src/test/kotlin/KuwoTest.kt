package lyrics.sources

import kotlin.test.Test
import kotlin.test.assertEquals

class KuwoTest {
    /** `[kuwo:25]` is octal 21: offsets halve by 2·2, lengths by 2·1. Translation lines (all <0,0>) go. */
    @Test fun lrcxDecodesToKrc() {
        val lrcx = "[kuwo:25]\n[00:01.50]<400,0>Hi<1000,-200>there\n[00:03.00]<0,0>翻译"
        assertEquals("[1500,800]<100,200,0>Hi<200,600,0>there", kuwoKrc(lrcx))
    }

    @Test fun noKeyNoWords() = assertEquals("", kuwoKrc("[00:01.00]<10,10>x"))

    @Test fun xorIsItsOwnInverse() {
        val raw = "user=12345,web,web,web&rid=MUSIC_1".toByteArray()
        assertEquals(raw.toList(), kuwoXor(kuwoXor(raw)).toList())
    }
}

class PeopleListTest {
    @Test fun desktopShapeKeepsCommasAndIds() {
        val got = personList("""[{"name": "gcc", "id": "unison:abc"}, {"name": "a ,b", "id": "816"}]""")
        assertEquals(listOf(Person("gcc", "unison:abc"), Person("a ,b", "816")), got)
        assertEquals(3, personList(addPerson("""[{"name":"x"},{"name":"y"}]""", "z")).size)
        assertEquals("x, z", addPerson("x", "z"))
    }
}
