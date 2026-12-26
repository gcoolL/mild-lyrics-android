package lyrics.document

/**
 * What language a lyric is actually in, when the file's own answer is wrong.
 *
 * Ported from the desktop's `words/language.py`. Every provider stamps a language code on
 * its documents and a good share of them are guesses made by a machine on a
 * few hundred words. The failure mode is specific and always the same shape:
 * an English lyric comes back as some other Latin-script language with a small
 * corpus behind it -- `pcm` (Nigerian Pidgin), `sco` (Scots), `nl`, `af`.
 *
 * That code is not decoration. It goes into the file as `xml:lang`, it picks
 * the hyphenation patterns a word is cut into syllables with, and it is what a
 * reader is told the song is. A wrong one is wrong three times over.
 *
 * The script is asked first, then each language's short words, and a claim is
 * only overruled where the words lead it three times over.
 */

private val ENGLISH: Set<String> = """
a about after all am an and any are as at back be because been before but by
can cause come could did do does don't down for from get go going got had has
have he her here him his how i i'm if in is it it's just know let like ll me
more my never no not now of oh on one only or our out over re said say see she
should so some still take tell than that the them then there these they this
through time to too up us ve want was way we well were what when where which
who why will with would you your
""".trim().split(Regex("\\s+")).toSet()

private val NEAR_ENGLISH: Set<String> = setOf(
    "sco", "pcm", "jam", "gd", "ga", "cy", "af", "fy",
    "lb", "nds", "bar", "gsw", "en-x", "und", "unknown")

private val WORD = Regex("\\p{L}+(?:'\\p{L}+)?")

/** Where a share this high says the words are English whatever the code says. */
const val ENGLISH_AT = 0.20

/**
 * The dominant writing system, by character counts.
 *
 * Read off each character's Unicode NAME rather than its script property, the
 * way the desktop does -- the two disagree about a handful of marks (the
 * prolonged sound mark is script COMMON and named KATAKANA-HIRAGANA), and
 * agreeing with the desktop is the point.
 */
fun scriptOf(text: String?): String {
    val tally = linkedMapOf<String, Int>()
    var i = 0
    val s = text ?: ""
    while (i < s.length) {
        val cp = s.codePointAt(i)
        i += Character.charCount(cp)
        if (!Character.isLetter(cp)) continue
        val name = Character.getName(cp) ?: continue
        for ((key, mark) in MARKS) {
            if (name.contains(mark)) {
                tally[key] = (tally[key] ?: 0) + 1
                break
            }
        }
    }
    return tally.maxByOrNull { it.value }?.key ?: ""
}

// Order matters and the first match wins, exactly as the desktop walks it.
private val MARKS = listOf(
    "hangul" to "HANGUL", "cjk" to "CJK",
    "kana" to "HIRAGANA", "kana" to "KATAKANA",
    "cyrillic" to "CYRILLIC", "arabic" to "ARABIC",
    "hebrew" to "HEBREW", "greek" to "GREEK",
    "thai" to "THAI", "devanagari" to "DEVANAGARI",
    "latin" to "LATIN",
)

/** How much of the text is made of English function words, 0..1. */
fun englishShare(text: String?): Double {
    val words = WORD.findAll(text ?: "").map { it.value.lowercase() }.toList()
    if (words.size < 12) return 0.0
    return words.count { it in ENGLISH }.toDouble() / words.size
}

/**
 * The commonest short words of each language in Latin letters, "j'" for one
 * written onto the next word. Afrikaans and Catalan are here so that they are
 * not taken for Dutch and Spanish.
 */
private val COMMON: Map<String, String> = linkedMapOf(
    "en" to """
        a about after again ain't all always am an and any are around as at
        away be because been before but by can can't 'cause cause come could
        did didn't do does doesn't don't down ever every feel feeling for from
        get give go going gone gonna got gotta had has have he he's her here
        him his how i i'd i'll i'm i've if in into is isn't it it's just keep
        know let let's like little make me more my myself never no nobody
        nothing now of off oh on one only or our out over right said say see
        she she's should so some someone something still take tell than that
        that's the their them then there there's these they they're thing
        things think this those through 'til time to too under until up us
        wanna want was way we we'll we're we've well were what what's when
        where which who why will with without won't would you you'll you're
        you've your yours""",
    "nl" to """
        aan al alle alleen als altijd ben bij daar dan dat de deze die dit doen
        door dus echt een eens en er even gaan geen geef had heb hebben heeft
        heel het hier hij hoe hun iets ik in is ja je jij jou jouw kan kom kon
        laat maar me mee meer met mij mijn moet m'n naar niemand niet niets nog
        nooit nu of om omdat ons ook op over soms staat te tot tussen uit van
        veel voel voor waar waarom want was wat we weer weet wel wie wij wil
        wordt zal ze zeg zei zich zijn zo zoals zonder zou z'n 'k 't 's da's
        'm""",
    "de" to """
        aber alle alles als am an auf aus bei bin bis bist da dann das dass
        dein deine dem den der des dich die dir doch du durch ein eine einen
        einer er es für ganz gibt hab habe haben hat hier ich ihr im immer in
        ist ja jetzt kann kein keine kommt mach man mehr mein meine meinen mich
        mir mit nach nicht nichts nie noch nur ob oder ohne schon sein sich sie
        sind so über um und uns unser unsre viel vom von vor war warum was weil
        weiß wenn wer wie wieder will wir wird wo zu zum zur""",
    "fr" to """
        à ai alors au aussi aux avec bien c' ça ce ces cette comme d' dans de
        des dit donc du elle en encore es est et était étais être eux faire
        fais fait faut il ils j' je jamais juste l' la là le les leur lui m'
        ma mais me même mes moi mon n' ne ni nos notre nous on ont où ou par
        pas personne peut plus pour pourquoi qu' quand que quel qui quoi rien
        s' sa sais sans se ses si son sont suis sur t' ta te tes toi ton tous
        tout toute toujours très trop tu un une va vais veux vie viens voir
        vous y""",
    "es" to """
        a ahora al algo amor aquí así aunque ay bien como cómo con contigo
        cuando de del desde donde dónde dos el él ella en eres es esa ese eso
        esta está están estás este esto estoy fue ha hasta hay he hoy la las le
        lo los más me mi mí mis muy nada ni no nos nunca o para pero por porque
        pa' puede puedo que qué quien quién quiero sé se ser si sí siempre sin
        solo sólo son soy su sus también tan te tengo ti tiene tienes todo
        todos tu tú tus un una va vamos voy y ya yo""",
    "pt" to """
        a agora ainda ao aqui as assim até bem com como da das de dela dele
        depois do dos e é ela ele em então era essa esse está estou eu faz foi
        gente há isso já lá mais mas me mesmo meu mim minha muito na nada não
        nas nem no nos nós nossa nosso nunca o onde os ou para pela pelo por
        porque pra pro quando que quem quero se sei sem sempre ser seu só sou
        sua também te tem tenho ti tô todo tu tudo um uma vai você vocês vou""",
    "it" to """
        a adesso ai al alla anche ancora bene c' che chi ci come con cosa così
        d' da dai dal dalla davvero dei del della delle dentro di dove è e era
        fa forse fra già gli ha hai ho i il in io l' la le lei lo loro lui m'
        ma mai me mi mia mie mio nei nel nella nelle niente no noi non o ogni
        per perché più poi qualcosa quando quello questa questo qui sa sai se
        sei sempre senza si sì so solo sono sta stai sto su sua sul sulla suo
        t' te ti tra tu tua tuo tutta tutti tutto un un' una uno va vai voglio""",
    "sv" to """
        aldrig alla allt att av bara blir dag då de dem den där det detta dig
        din dina ditt du efter ej eller en ett för från få får går gör ha han
        har här hon honom hos hur i igen in inga ingen inget inte jag kan
        kanske kommer kom man med mer mig min mina mitt mot när nu någon något
        när och också om oss på samma säger sig ska skulle som så till under
        upp ut utan vad var varför vem vi vid vill är över""",
    "no" to """
        aldri alle alt at av bare ble blir da de deg dem den der det din dine
        ditt du eg ei en er et etter for fra får går gjør ha han har her hun
        hva hvem hvis hvor hvorfor i igjen ikke ikkje ingen inn jeg kan kom
        kommer med meg mer mi min mine mitt mot må når noe noen nå og også om
        opp oss på sa sammen seg selv sier skal skulle som så til uten ut var
        ved vi vil være""",
    "da" to """
        af aldrig alle alt at bare blev bliver da de dem den der det dig din
        dine dit du efter en er et for fra får går gør ha han har her hende
        hun hvad hvem hvis hvor hvorfor i igen ikke ind ingen jeg kan kom
        kommer med meget mere mig min mine mit mod må når nej noget nogen nu
        og også om op os på sammen selv sig siger skal skulle som så til uden
        ud var ved vi vil være""",
    "fi" to """
        ei ja jos joka kaikki kanssa kun kuin koko minä mä mun minun mua mulle
        mut mutta mitä miksi missä mikä niin nyt oli olen olet on oo ovat sä
        sun sinä sinun sua sulle se sen siitä sitä tää tämä tän vaan vain vielä
        voi että en enää et hän me ne aina ikinä taas tai""",
    "pl" to """
        a ale bez bo by być był była było chcę co coś czy dla do gdy gdzie go
        i ich ja jak jest jestem jesteś już każdy kiedy kto mam mi mnie mną
        może my na nas nic nie niech nigdy o od on ona po pod przez przy sam są
        się swój ta tak tam te tego ten to tu twój ty tylko tym w we więc
        wszystko z za ze znów że żeby""",
    "cs" to """
        a ale ani až bez by být byl byla bych co já jak jako jde je jen jenom
        jsem jsi jsme já když kdo kde ke ku ještě už má mám máš mě mi mně můj
        my na nad nám nás ne není nic o od on po pod pro proč před při s se si
        sám tak tam tě ti to tobě tu tvůj ty u v ve víc všechno z za ze že""",
    "hu" to """
        a az és hogy nem is egy ez csak de ha én te mi már még meg mert mint
        most ott itt van volt vagy vagyok nekem neked engem téged minden semmi
        sem soha mindig úgy így aki ami ki el fel le be nincs lesz kell""",
    "ro" to """
        a al ai am ale ale asta așa ca că când cât ce cei cine cu cum da dar de
        din e ea ei el este ești eu fac fără fi i iar în îmi îți la le lui mă
        mai mea mei meu mi mine nu nici noi o oare pe pentru prin sa să sau se
        și si sunt spre ta tău te tine toate tot tu un una unde va vreau""",
    "tr" to """
        ama ben bana beni benim bir biz bu çok da daha de değil en gel gibi
        gün ha hep her hiç için ile kadar kim ki mı mi mu mü ne neden niye o
        olsun olur onu sana sen seni senin sonra şimdi şu var ve ya yok zaman
        artık yine böyle""",
    "id" to """
        aku kamu kau ku mu yang dan di ke dari ini itu tak tidak ada akan apa
        bila bukan cinta dalam dengan dia hanya hati jangan jika kan karena
        kita lagi mengapa pada pernah saat sudah telah tapi untuk selalu
        semua seperti ingin bisa biar""",
    "tl" to """
        ako ang ano ay ba bakit di ka kang kahit kay ko kong kung lang mga mo
        mong muli na nang ng nga ngayon ni nila nito niya pa pag para pero sa
        siya sana sayo sila tayo wala walang yan""",
    "vi" to """
        anh em tôi ta mình không có là và của cho đã đang sẽ người yêu nhau một
        những khi này đó về với trong như còn ơi thì mà được ai đi đến nơi""",
    "af" to """
        aan alles as baie by daar dan dat die dis dit ek en gaan gee hart het
        hier hom hulle hy in is jou jy kan kom laat maar met moet my na nie nog
        nou om ons oor op saam sal se sien so soos sy te toe tot uit van vanaand
        vir voel wag was wat weer wees weet wil 'n""",
    "ca" to """
        a al amb als aquest aquesta així això com d' de del dels des el els em
        en encara és ets et fins ha hem hi i jo l' la les li m' mai més meu
        meva molt n' no nosaltres o on per però perquè qual quan que què res
        s' sense ser si sóc som són t' tan teu teva tot tots tu un una va vas
        vull""",
)

/** "nb" and "nn" are Norwegian. */
private val SAME = mapOf("nb" to "no", "nn" to "no", "fil" to "tl", "in" to "id")

/** Codes that say nothing. */
private val NO_CLAIM = setOf("und", "unknown", "mis", "mul")

private val SPOKEN = Regex("'?[\\p{L}\\p{Nl}\\p{No}]+(?:'[\\p{L}\\p{Nl}\\p{No}]*)?")

// A language is named once this share of the words are its own and, counting
// only words the two do not share, it leads every other LEAD times over; a
// claim is overruled where it is led OVERRULED times over.
private const val NAMED_AT = 0.15
private const val NAMED_LEAD = 1.5
private const val OVERRULED = 3.0
private const val FEWEST = 8        // words, before their language is asked
private const val READ_TO = 6000    // characters; a text-art line has a million

/** {short word: the languages it is one of}. */
private val WHOSE: Map<String, Set<String>> by lazy {
    val out = HashMap<String, MutableSet<String>>()
    for ((lang, words) in COMMON) for (w in words.trim().split(Regex("\\s+"))) out.getOrPut(w) { mutableSetOf() }.add(lang)
    out
}

/**
 * {languages: the share of the words that are short words of exactly those};
 * empty for a text too short to say. A word sung over and over ("la la la")
 * counts a few times, not every time.
 */
private fun tally(text: String): Map<Set<String>, Double> {
    val words = SPOKEN.findAll(text.take(READ_TO).lowercase().replace('\u2019', '\'')).map { it.value }.toList()
    if (words.size < FEWEST) return emptyMap()
    val most = 2 + words.size / 25
    val out = LinkedHashMap<Set<String>, Int>()
    var whole = 0
    for ((w, times) in words.groupingBy { it }.eachCount()) {
        val n = minOf(times, most)
        whole += n
        val at = w.indexOf('\'')
        val of = WHOSE[w] ?: WHOSE[w.trim('\'')] ?: (if (at > 0) WHOSE[w.substring(0, at + 1)] else null) ?: continue
        out[of] = (out[of] ?: 0) + n
    }
    return out.mapValues { it.value.toDouble() / whole }
}

/** The share of the words that are [lang]'s and not [other]'s. */
private fun apart(tally: Map<Set<String>, Double>, lang: String, other: String = ""): Double =
    tally.entries.sumOf { (of, n) -> if (lang in of && other !in of) n else 0.0 }

/** The language of a text in Latin letters, "" where none stands out. */
private fun byWords(text: String): String {
    val t = tally(text)
    return COMMON.keys.firstOrNull { lang ->
        apart(t, lang) >= NAMED_AT &&
            COMMON.keys.all { it == lang || apart(t, lang, it) > NAMED_LEAD * apart(t, it, lang) }
    } ?: ""
}

/** Scripts that name their language, by the first word of a letter's Unicode name. */
private val BY_SCRIPT = mapOf("HANGUL" to "ko", "GREEK" to "el", "THAI" to "th", "HEBREW" to "he",
    "GEORGIAN" to "ka", "ARMENIAN" to "hy", "BENGALI" to "bn", "TAMIL" to "ta", "TELUGU" to "te",
    "GUJARATI" to "gu", "GURMUKHI" to "pa", "KANNADA" to "kn", "MALAYALAM" to "ml", "DEVANAGARI" to "hi")

/** The script each language that has one of its own is written in. */
private val FAMILY = BY_SCRIPT.entries.associate { it.value to it.key } +
    listOf("ja", "zh", "yue").associateWith { "HAN" } +
    listOf("ru", "uk", "be", "bg", "sr").associateWith { "CYRILLIC" } +
    listOf("ar", "fa", "ur").associateWith { "ARABIC" }

/**
 * {script: its share of the letters}. A block of Hangul, kana or kanji says as
 * much as two or three letters, and counts for that.
 */
private fun lettersOf(text: String): Map<String, Double> {
    val out = LinkedHashMap<String, Double>()
    val s = text.take(READ_TO)
    var i = 0
    while (i < s.length) {
        val cp = s.codePointAt(i)
        i += Character.charCount(cp)
        if (!Character.isLetter(cp)) continue
        var key = if (cp < 0x250) "LATIN" else (Character.getName(cp) ?: "?").replace('-', ' ').substringBefore(' ')
        if (key == "HIRAGANA" || key == "KATAKANA" || key == "CJK") key = "HAN"
        out[key] = (out[key] ?: 0.0) + if (key == "HAN" || key == "HANGUL") 2.5 else 1.0
    }
    val whole = out.values.sum()
    return out.mapValues { it.value / whole }
}

/** Which language Cyrillic letters spell, by the ones only it has. */
private fun cyrillic(text: String): String {
    val low = text.lowercase()
    fun has(letters: String) = low.any { it in letters }
    return when {
        has("ў") -> "be"
        has("їєґ") || has("і") && !has("ыэ") -> "uk"
        has("ђћџљњ") -> "sr"
        has("ыэё") && !has("әғқңөұүһ") -> "ru"
        has("ъ") && low.length >= 200 -> "bg"
        else -> ""
    }
}

/** Arabic, Persian or Urdu, by whose letters the text is typed with. */
private fun arabic(text: String): String {
    fun n(letters: String) = text.count { it in letters }
    return if (n("ٹڈڑںے") * 100 > text.length) "ur" else if (n("یکگچپژ") > n("يكةىأإ")) "fa" else "ar"
}

/** A code for text that came with none, or "" where the words do not make it clear. */
fun guessLanguage(text: String): String {
    val top = lettersOf(text).maxByOrNull { it.value }?.key ?: return ""
    val said = text.take(READ_TO)
    return when (top) {
        "LATIN" -> byWords(text)
        "HAN" -> if (said.count { it in '\u3040'..'\u30ff' } * 10 >
            said.count { it in '\u3400'..'\u4dbf' || it in '\u4e00'..'\u9fff' }) "ja" else "zh"
        "CYRILLIC" -> cyrillic(said)
        "ARABIC" -> arabic(said)
        else -> BY_SCRIPT[top] ?: ""
    }
}

/** Whether a claim of [short] stands on a text that reads as [got]. A language this cannot tell always does. */
private fun claimHolds(short: String, got: String, text: String): Boolean {
    if (short in NO_CLAIM) return false
    val mine = FAMILY[short]
    val theirs = FAMILY[got]
    if (mine != null) {
        if ((lettersOf(text)[mine] ?: 0.0) >= 0.03) return true     // kanji alone is Japanese too
        return theirs == null && got != "en"                        // romanised, perhaps
    }
    if (short !in COMMON) return true
    val t = tally(text)
    return theirs == null && apart(t, short, got) * OVERRULED > apart(t, got, short)
}

/**
 * The language to use, and why -- [claimed] unless the text says otherwise.
 *
 * The reason is empty when the claim stands, and a sentence worth showing when
 * it does not: a code being quietly rewritten is exactly as unhelpful as a
 * code being quietly wrong.
 */
fun checkLanguage(claimed: String?, text: String): Pair<String, String> {
    val want = (claimed ?: "").trim()
    val short = want.lowercase().replace("_", "-").substringBefore("-").let { SAME[it] ?: it }
    if (short.isEmpty()) return want to ""
    val share = englishShare(text)
    if (share >= ENGLISH_AT && short in NEAR_ENGLISH && scriptOf(text) == "latin") return "en" to
        ("the words are English (${Math.round(share * 100)}% function " +
            "words) — “$want” looks like a provider's guess")
    val got = guessLanguage(text)
    if (got.isNotEmpty() && got != short && !claimHolds(short, got, text))
        return got to "the words read as “$got”, not “$want”"
    return want to ""
}

/** The language [text] is to be cut by: the claim where it stands, else what the words read as, else "". */
fun languageOf(claimed: String?, text: String): String = checkLanguage(claimed, text).first.ifEmpty { guessLanguage(text) }
