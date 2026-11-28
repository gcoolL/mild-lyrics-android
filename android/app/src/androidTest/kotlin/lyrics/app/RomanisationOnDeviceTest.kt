package lyrics.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import lyrics.sources.hangulReading
import lyrics.syllables.japaneseReading
import lyrics.syllables.pinyinPieces
import lyrics.syllables.pinyinReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Romanisation on the phone, not on the JVM.
 *
 * Both engines carry data that has to survive being packaged: Kuromoji's
 * dictionary is inside its jars and the pinyin table is a gzipped resource, and
 * a classloader that cannot find either fails at the first call rather than at
 * build time. That is exactly the class of fault that has reached a device
 * twice in this port already.
 */
@RunWith(AndroidJUnit4::class)
class RomanisationOnDeviceTest {

    @Test fun koreanNeedsNothingLoaded() {
        assertEquals("hangugeo", hangulReading("한국어"))
        assertEquals("silla", hangulReading("신라"))
    }

    @Test fun theChinesePhraseTableIsPackaged() {
        // If the resource is missing every reading comes back empty, so a
        // non-empty answer is the check that it loaded at all.
        val pieces = pinyinPieces("真情像草原")
        assertEquals(5, pieces.size)
        assertTrue("the pinyin table did not load", pieces.all { it.isNotEmpty() })
        assertEquals("zhēn", pieces[0])
        // The phrase table is what tells two readings of one character apart.
        assertEquals("háng", pinyinPieces("银行")[1])
        assertEquals("xíng", pinyinPieces("一行")[1])
        // And the third tone is a caron.
        assertTrue(pinyinReading("草").contains('ǎ'))
    }

    @Test fun theJapaneseDictionaryIsPackaged() {
        val got = japaneseReading("夕べに駆ける")
        assertTrue("Kuromoji returned nothing -- its dictionary is not packaged",
                   got.isNotEmpty())
        // A reading rather than a spelling: the kanji came back as sounds.
        assertTrue("got \"$got\", which still looks like kana or kanji",
                   got.all { it.code < 128 })
        // The particle rule is ours and must hold on the phone too.
        assertTrue(japaneseReading("私は学生").contains("wa"))
    }
}
