package daylight.store

import kotlinx.datetime.*

/** Hindi day and time words as the English the date parser reads: "aaj 5pm" is "today 5pm", "kal shaam 6 baje"
 * is "tomorrow 6 pm". Only for a request that sets a date, where "kal" can't be yesterday. An hour with no part of
 * the day ("5 baje") stays as it is: morning or evening would be a guess. */
internal object AssistantDates {
    private val hour = Regex("""\b(subah|savere|dopahar|shaam|sham|raat)( ko| ke| mein| me)? (\d{1,2})(:\d\d)?( baje)?\b""", RegexOption.IGNORE_CASE)
    private fun word(text: String) = Regex("\\b($text)\\b", RegexOption.IGNORE_CASE)
    private val aaj = word("aaj")
    private val kal = word("kal")
    private val parso = word("parso|parson")
    // The date parser reads a date at the end, and Hindi puts the verb there.
    private val verb = Regex("""\s+(tak |pe |par |ko )?(kar|karo|kardo|karna|rakh|rakho|daal|dal|shift|move)( kar)?( do| de| dena| dijiye)?( please| pls| na| yaar)*[.!]?\s*$""", RegexOption.IGNORE_CASE)

    private val clock = Regex("""\b(\d{1,2})(:[0-5]\d)? ?([ap])\.?m\b""", RegexOption.IGNORE_CASE)

    private fun timed(text: String) = hour.replace(text) { m ->
        val n = m.groupValues[3].toInt()
        val half = when (m.groupValues[1].lowercase()) {
            "subah", "savere" -> "am"
            "raat" -> if (n in 1..5 || n == 12) "am" else "pm" // "Raat 2 baje" is after midnight.
            "dopahar" -> if (n == 11) "am" else "pm"
            else -> "pm"
        }
        if (n in 1..12) "$n${m.groupValues[4]} $half" else m.value
    }

    /** Every time [text] gives with its half of the day, as HH:mm: "subah 8:20" is 08:20 and "6pm" is 18:00. */
    fun spokenTimes(text: String): Set<String> = clock.findAll(timed(text)).mapNotNull { m ->
        val n = m.groupValues[1].toInt().takeIf { it in 1..12 } ?: return@mapNotNull null
        val h = n % 12 + if (m.groupValues[3].equals("p", true)) 12 else 0
        h.toString().padStart(2, '0') + m.groupValues[2].ifEmpty { ":00" }
    }.toSet()

    fun english(text: String, today: LocalDate): String {
        val timed = timed(text)
        val later = today.plus(2, DateTimeUnit.DAY)
        val line = verb.replace(timed, "").replace(aaj, "today").replace(kal, "tomorrow")
        return line.replace(parso, "${later.dayOfMonth} ${later.month.name.lowercase()}")
    }
}
