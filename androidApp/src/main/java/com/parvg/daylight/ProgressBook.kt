package com.parvg.daylight

import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The last answers of the calls that read the whole library, so a page is there at once when the user comes back.
 * An answer from before a lock or unlock is never given out. */
internal class ProgressBook {
    private data class Page(val what: Any, val unlocked: Boolean)
    private class Answer(val stamp: Any, val value: Any)
    private val answers = LinkedHashMap<Page, Answer>()

    fun clear() = answers.clear()
    @Suppress("UNCHECKED_CAST")
    fun <T : Any> last(what: Any, unlocked: Boolean) = answers[Page(what, unlocked)]?.value as T?
    fun <T : Any> at(what: Any, unlocked: Boolean, stamp: Any): T? = if (answers[Page(what, unlocked)]?.stamp == stamp) last(what, unlocked) else null
    fun put(what: Any, unlocked: Boolean, stamp: Any, value: Any) {
        answers.remove(Page(what, unlocked))
        answers[Page(what, unlocked)] = Answer(stamp, value)
        if (answers.size > 12) answers.remove(answers.keys.first())
    }
}

/** What [read] says about [what], read away from the main thread. It is read again when the library changes, the minute
 * passes or the zone changes, and the last answer stays on screen meanwhile. A lock or unlock starts with nothing. */
@Composable internal fun <T : Any> Planner.kept(what: Any, read: () -> T): T? {
    val unlocked = state.unlocked
    val stamp = Triple(revision, now.toEpochSecond() / 60, now.zone)
    return key(what, unlocked) {
        produceState(book.last<T>(what, unlocked), stamp) {
            value = book.at(what, unlocked, stamp) ?: withContext(Dispatchers.Default) { read() }.also {
                if (unlocked == state.unlocked) book.put(what, unlocked, stamp, it)
            }
        }.value
    }
}
