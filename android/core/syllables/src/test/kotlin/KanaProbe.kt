package lyrics.syllables

import kotlin.test.Test

class KanaProbe {
    @Test fun sokuonInARealReading() {
        for (s in listOf("ワカッタ", "ダッタ",
                         "カサナッテ", "ッタ",
                         "だった")) {
            println("  $s -> ${kanaToRomaji(s)}")
        }
        println("  segments of 分かった:")
        for (seg in segments("分かった")) {
            println("    src=${seg.src} rom=${seg.rom}")
        }
    }
}
