package daylight.store

/** The longest assistant request, in Unicode code points of the trimmed text (an emoji counts once).
 * The hosted model reads 1,024 tokens: about 190 go to its rules, up to about 520 to the planner
 * context and 192 to the reply, leaving about 120 for the request. 300 code points of English
 * (~4.4 per token) or Hinglish (~3.4) fit in that. */
const val ASSISTANT_REQUEST_LIMIT = 300

internal const val ASSISTANT_REQUEST_TOO_LONG =
    "That’s more than I can read at once. Keep it under 300 characters, or split it into two requests."

/** How long [text] is as the assistant counts it: code points of the trimmed text. */
fun assistantRequestLength(text: String): Int {
    val trimmed = text.trim()
    var count = 0
    var i = 0
    while (i < trimmed.length) {
        i += if (trimmed[i].isHighSurrogate() && i + 1 < trimmed.length && trimmed[i + 1].isLowSurrogate()) 2 else 1
        count++
    }
    return count
}

/** [text] shortened to at most [ASSISTANT_REQUEST_LIMIT] code points, never splitting a surrogate pair.
 * For dictation and pasted text; typed input should stop at the limit instead. */
fun assistantClampRequest(text: String): String {
    var count = 0
    var i = 0
    while (i < text.length) {
        val step = if (text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
        if (!text[i].isWhitespace() || count > 0) {
            if (count == ASSISTANT_REQUEST_LIMIT) return text.substring(0, i).trimEnd()
            count++
        }
        i += step
    }
    return text
}
