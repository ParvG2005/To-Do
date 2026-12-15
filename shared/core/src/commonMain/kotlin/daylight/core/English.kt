package daylight.core

/** English matching keys for local presets. Non-English titles retain Unicode words.
 * Algorithm reference: https://snowballstem.org/algorithms/english/stemmer.html
 * Stop words: https://snowballstem.org/algorithms/english/stop.txt
 */
private val stop = """
    a an the and or if but because as until while nor no not only own same so than too very
    i me my mine myself we us our ours ourselves you your yours yourself yourselves
    he him his himself she her hers herself it its itself they them their theirs themselves
    what which who whom this that these those here there when where why how
    all any both each few more most other some such
    am is are was were be been being have has had having do does did doing
    of at by for with about against between into through during before after above below
    to from up down in out on off over under again further then once
    can will would should could ought must shall
    i'm i've i'll i'd you're you've you'll you'd he's he'll he'd she's she'll she'd it's it'll it'd
    we're we've we'll we'd they're they've they'll they'd that's who's what's here's there's when's where's why's how's
    isn't aren't wasn't weren't hasn't haven't hadn't doesn't don't didn't won't wouldn't shan't shouldn't can't cannot couldn't mustn't let's
    go session start todo
""".trim().split(Regex("\\s+")).toSet()

private val tokens = Regex("[\\p{L}\\p{N}]+(?:'[\\p{L}]+)?")
fun normalizedWords(text: String): List<String> {
    val words = tokens.findAll(text.lowercase().replace('’', '\'')).map { it.value }.toList()
    if (words.any { word -> word.any { it.isLetter() && it !in 'a'..'z' } }) return words
    return words.filterNot { it in stop }.map { stem(it.removeSuffix("'s")) }
}

private fun Char.vowel() = this in "aeiouy"
private fun String.region(start: Int) =
    ((start + 1 until length).firstOrNull { this[it - 1].vowel() && !this[it].vowel() }?.plus(1) ?: length)
private fun String.shortEnding(): Boolean = when {
    this == "past" -> true
    length == 2 -> first().vowel() && !last().vowel()
    length >= 3 -> !this[length - 3].vowel() && this[length - 2].vowel() && !last().vowel() && last() !in "wxY"
    else -> false
}

private val endings2 = mapOf(
    "ization" to "ize", "ational" to "ate", "fulness" to "ful", "ousness" to "ous", "iveness" to "ive",
    "tional" to "tion", "biliti" to "ble", "lessli" to "less", "entli" to "ent", "ation" to "ate",
    "alism" to "al", "aliti" to "al", "ousli" to "ous", "iviti" to "ive", "fulli" to "ful", "ogist" to "og",
    "enci" to "ence", "anci" to "ance", "abli" to "able", "izer" to "ize", "ator" to "ate", "alli" to "al",
    "bli" to "ble", "ogi" to "og", "li" to ""
)
private val endings3 = mapOf(
    "ational" to "ate", "tional" to "tion", "alize" to "al", "icate" to "ic", "iciti" to "ic",
    "ative" to "", "ical" to "ic", "ness" to "", "ful" to ""
)
private val endings4 = "ement ance ence able ible ment ant ent ism ate iti ous ive ize ion al er ic".split(' ').associateWith { "" }
private val endings1 = listOf("eedly", "ingly", "edly", "eed", "ing", "ed")
private val exceptionalRegions = listOf("gener", "commun", "arsen", "past", "univers", "later", "emerg", "organ", "inter")

private fun stem(input: String): String {
    if (input.length < 3 || input.any { it !in 'a'..'z' }) return input
    when (input) {
        "sky", "news", "howe", "atlas", "cosmos", "bias", "andes" -> return input
        "skis" -> return "ski"
        "skies" -> return "sky"
        "idly" -> return "idl"
        "gently" -> return "gentl"
        "ugly" -> return "ugli"
        "early" -> return "earli"
        "singly" -> return "singl"
    }
    var word = buildString {
        for (char in input) append(if (char == 'y' && (isEmpty() || last().vowel())) 'Y' else char)
    }
    val r1 = exceptionalRegions.firstOrNull { word.startsWith(it) }?.length ?: word.region(0)
    val r2 = word.region(r1)
    word = when {
        word.endsWith("sses") -> word.dropLast(2)
        word.endsWith("ied") || word.endsWith("ies") -> word.dropLast(if (word.length > 4) 2 else 1)
        word.endsWith("us") || word.endsWith("ss") -> word
        word.endsWith('s') && word.dropLast(2).any { it.vowel() } -> word.dropLast(1)
        else -> word
    }
    val inflection = endings1.firstOrNull { word.endsWith(it) }
    if (inflection != null) {
        val base = word.dropLast(inflection.length)
        word = when {
            inflection.startsWith("eed") -> if (base.length >= r1) base + "ee" else word
            inflection == "ing" && base.length == 2 && !base[0].vowel() && base[1] == 'y' -> base.take(1) + "ie"
            inflection == "ing" && base in setOf("inn", "out", "cann", "herr", "earr", "even") -> word
            base.none { it.vowel() } -> word
            base.endsWith("at") || base.endsWith("bl") || base.endsWith("iz") -> base + "e"
            base.length >= 2 && base.last() == base[base.length - 2] && base.last() in "bdfgmnprt" ->
                if (base.length == 3 && base[0] in "aeo") base else base.dropLast(1)
            r1 >= base.length && base.shortEnding() -> base + "e"
            else -> base
        }
    }
    if (word.length > 2 && word.last() in "yY" && !word[word.length - 2].vowel()) word = word.dropLast(1) + "i"
    fun apply(endings: Map<String, String>, region: Int) {
        val ending = endings.keys.firstOrNull { word.endsWith(it) } ?: return
        val prefix = word.dropLast(ending.length)
        if (prefix.length < region) return
        when (ending) {
            "ogi" -> if (!prefix.endsWith('l')) return
            "li" -> if (prefix.last() !in "cdeghkmnrt") return
            "ative" -> if (prefix.length < r2) return
            "ion" -> if (prefix.last() !in "st") return
        }
        word = prefix + endings.getValue(ending)
    }
    apply(endings2, r1)
    apply(endings3, r1)
    apply(endings4, r2)
    if (word.endsWith('e') && (word.lastIndex >= r2 || word.lastIndex >= r1 && !word.dropLast(1).shortEnding()) ||
        word.endsWith("ll") && word.lastIndex >= r2) word = word.dropLast(1)
    return word.lowercase()
}
