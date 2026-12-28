package daylight.core

import kotlinx.serialization.Serializable

/** What the person asked to be called. While [showName] is off the apps greet without it and show no initials. */
@Serializable data class Profile(val name: String, val showName: Boolean = true) {
    fun checked(): Profile {
        val clean = name.split(Regex("\\s+")).filter { it.isNotEmpty() }.joinToString(" ")
        require(clean.any { !it.isWhitespace() && it.category !in unseen }) { "Enter a name, or choose Not now." }
        require(codePoints(clean).size <= 60) { "Use a name of up to 60 characters." }
        return copy(name = clean)
    }
}

/** What the apps show. [name] is there for Edit profile even while it is hidden; [greetingName] and [initials] are
 * null whenever the name should not be seen, which asks for the neutral greeting. [asked]: never ask again. */
@Serializable data class ProfileView(
    val name: String?, val showName: Boolean, val asked: Boolean, val greetingName: String?, val initials: String?
)

/** One of the optional first things to do. */
@Serializable data class FirstStep(val id: String, val done: Boolean, val dismissed: Boolean)

private val unseen = setOf(CharCategory.FORMAT, CharCategory.CONTROL, CharCategory.UNASSIGNED)
private val marks = setOf(CharCategory.NON_SPACING_MARK, CharCategory.COMBINING_SPACING_MARK, CharCategory.ENCLOSING_MARK)
private val viramas = setOf(0x94D, 0x9CD, 0xACD, 0xB4D, 0xC4D, 0xD4D)

private fun codePoints(text: String): List<Int> {
    val points = mutableListOf<Int>()
    var i = 0
    while (i < text.length) {
        val pair = text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()
        points += if (pair) 0x10000 + ((text[i].code - 0xD800) shl 10) + (text[i + 1].code - 0xDC00) else text[i].code
        i += if (pair) 2 else 1
    }
    return points
}

private fun text(points: List<Int>) = buildString {
    for (p in points) if (p < 0x10000) append(p.toChar()) else {
        append(((p - 0x10000 shr 10) + 0xD800).toChar()); append(((p - 0x10000 and 0x3FF) + 0xDC00).toChar())
    }
}

private fun isFlag(p: Int) = p in 0x1F1E6..0x1F1FF
private fun isLetter(p: Int) = if (p < 0x10000) p.toChar().isLetterOrDigit() else p !in 0x1F000..0x1FAFF
private fun isPicture(p: Int) = p in 0x1F000..0x1FAFF || p < 0x10000 && p.toChar().category == CharCategory.OTHER_SYMBOL
private fun extends(p: Int) = p == 0x200D || p in 0x1F3FB..0x1F3FF || p in 0xE0020..0xE01EF || p < 0x10000 && p.toChar().category in marks

/** The first character as a person sees it: with its accents and vowel signs, and an emoji with all its parts. */
private fun firstCharacter(points: List<Int>): List<Int> {
    var end = if (isFlag(points[0]) && points.size > 1 && isFlag(points[1])) 2 else 1
    while (end < points.size) {
        val before = points[end - 1]
        val joined = before == 0x200D && isPicture(points[end]) || before in viramas && isLetter(points[end]) ||
            points[0] in 0x1100..0x115F && points[end] in 0x1160..0x11FF
        if (!joined && !extends(points[end])) break
        end++
    }
    return points.subList(0, end)
}

/** One or two characters for the avatar: from the first and the last word that has a letter, or else one emoji. */
fun initials(name: String): String {
    fun starts(match: (Int) -> Boolean) = name.split(Regex("\\s+")).map(::codePoints).mapNotNull { word ->
        word.indexOfFirst(match).takeIf { it >= 0 }?.let { firstCharacter(word.subList(it, word.size)) }
    }
    // A keycap such as 1️⃣ starts with a digit, which is as good an initial.
    val letters = starts(::isLetter).ifEmpty { return starts { isFlag(it) || isPicture(it) }.firstOrNull()?.let(::text).orEmpty() }
    val chosen = if (letters.size == 1) letters else listOf(letters.first(), letters.last())
    // Two Arabic letters side by side would join up and read as a word.
    return chosen.joinToString(if (chosen.all { it[0] in 0x600..0x8FF }) "\u200C" else "") {
        text(it).replaceFirstChar { first -> first.titlecaseChar() }
    }
}
