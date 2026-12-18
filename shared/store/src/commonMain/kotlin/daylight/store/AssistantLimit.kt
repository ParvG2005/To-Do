package daylight.store

/** What the hosted model answering this app can read. The server says which model serves the app's channel,
 * and the app sizes its request field, prompt window and reply reserve to match.
 * [requestLimit] is in Unicode code points of the trimmed text (an emoji counts once). */
enum class AssistantModel(val window: Int, val requestLimit: Int, val responseTokens: Int) {
    /** Qwen3 1.7B, 1,024 tokens: about 190 go to its rules, up to about 520 to the planner context and 192 to
     * the reply, leaving about 120 for the request. 300 code points of English (~4.4 per token) or Hinglish
     * (~3.4) fit in that. */
    SMALL(1024, 300, 192),
    /** Qwen3 4B, 4,096 tokens: broad review questions on a 260-task library measured about 2,100 prompt
     * tokens. A command costs about 31 tokens (p50) to 47 (p99) in training replies, so a full 16-command
     * reply needs about 770; 768 leaves the prompt more than 3,300. */
    LARGE(4096, 1000, 768);

    val tooLong: String get() =
        "That’s more than I can read at once. Keep it under ${formatted(requestLimit)} characters, or split it into two requests."
}

private fun formatted(n: Int) = if (n >= 1000) "${n / 1000},${(n % 1000).toString().padStart(3, '0')}" else n.toString()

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

/** [text] shortened to at most [limit] code points, never splitting a surrogate pair.
 * For dictation and pasted text; typed input should stop at the limit instead. */
fun assistantClampRequest(text: String, limit: Int): String {
    var count = 0
    var i = 0
    while (i < text.length) {
        val step = if (text[i].isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
        if (!text[i].isWhitespace() || count > 0) {
            if (count == limit) return text.substring(0, i).trimEnd()
            count++
        }
        i += step
    }
    return text
}
