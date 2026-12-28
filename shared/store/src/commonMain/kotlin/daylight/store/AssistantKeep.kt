package daylight.store

import daylight.core.*

/** Reads "delete these, but keep that one" in the ways people write it, in English and Hinglish: "Ghar ka sab delete kar do
 * except jio bill", "Except for gym, clear all of Ghar", "delete A, B and C. C mat hatana".
 *
 * Task and list names are swapped for tokens first, so a word inside a title ("Gym without phone") is never taken for an
 * instruction. A delete passes only when every task in it is named in the delete part, or its whole list or parent is, none
 * of them is one to keep, and nothing negative is left that this does not understand. */
internal class AssistantKeep(private val scope: AssistantContext) {
    private val names = buildList {
        for (t in scope.tasks.values) add(words(t.title) to "t:${t.id}")
        for (l in scope.lists.values) add(words(l.name) to "l:${l.id}")
    }.filter { it.first.isNotBlank() }.groupBy({ it.first }, { it.second }).toList().sortedByDescending { it.first.length }

    private fun tokens(request: String): Pair<String, Map<String, List<String>>> {
        var text = plain(request).lowercase()
        val meaning = mutableMapOf<String, List<String>>()
        for ((name, ids) in names) {
            val title = Regex("""(?<![\p{L}\p{N}])""" + name.split(" ").joinToString("""[^\p{L}\p{N}]+""") { Regex.escape(it) } + """(?![\p{L}\p{N}])""")
            if (!title.containsMatchIn(text)) continue
            val token = "qz${letters(meaning.size)}z"
            meaning[token] = ids
            text = title.replace(text, " $token ")
        }
        return text.replace('’', '\'').replace(Regex("""\s+"""), " ").trim() to meaning
    }
    // Letters only, so a token is one word and never looks like a number, a date or another title.
    private fun letters(n: Int) = "${'a' + n / 26 % 26}${'a' + n % 26}"

    /** The tasks the request asks to keep, whatever else it says: no delete may touch them. */
    val kept: Set<String> by lazy {
        if (scope.said.size != 1) return@lazy emptySet()
        val (text, meaning) = tokens(scope.request)
        listOf(after, before).flatMap { it.findAll(text) }.flatMap { m -> token.findAll(m.value).flatMap { meaning[it.value].orEmpty() } }
            .filter { it.startsWith("t:") }.mapTo(mutableSetOf()) { it.drop(2) }
    }

    fun allows(ids: List<String>): Boolean {
        if (scope.said.size != 1) return false
        val (text, meaning) = tokens(scope.request)
        val kept = mutableSetOf<String>()
        // "Delete A, B and C, C mat hatana" keeps C. In "sab delete karo, A, B aur C mat hatana" A may be one to keep as well,
        // so a name right before the run counts as a delete only when the run repeats something said earlier.
        for (m in after.findAll(text)) {
            val earlier = text.take(m.range.first)
            if (listed.containsMatchIn(earlier) && token.findAll(m.value).any { it.value !in earlier }) return false
        }
        var rest = text
        for (pattern in listOf(after, before)) rest = pattern.replace(rest) { m ->
            token.findAll(m.value).forEach { kept += meaning[it.value].orEmpty() }
            " , "
        }
        if (kept.isEmpty() || kept.any { it.startsWith("l:") } || unread.containsMatchIn(rest) || !remove.containsMatchIn(rest)) return false
        val named = token.findAll(rest).flatMap { meaning[it.value].orEmpty() }.toSet()
        val bulk = everything.containsMatchIn(rest)
        return ids.all { id ->
            val t = scope.tasks[id] ?: return false
            if ("t:$id" in kept) return false
            val parents = generateSequence(t.parentId) { scope.tasks[it]?.parentId }.take(16)
            "t:$id" in named || bulk && ("l:${t.listId}" in named || parents.any { "t:$it" in named })
        }
    }

    private companion object {
        const val T = """qz[a-z]{2}z"""
        val token = Regex(T)
        const val SOFTENER = """(?:(?:and|but|par|lekin|magar|though|phir|sorry|actually|wait|oh|no|nahi|ruko|hmm|please|pls|just|only|bas)[ ,.]+)*"""
        const val DROP = """(?:delete|remove|clear|trash|touch|hata\w*|mita\w*)"""
        /** "except T", "keep T", "don't delete T and T" */
        val before = Regex("""\b$SOFTENER(?:except(?: for)?|excluding|other than|apart from|leaving|leave|keep|not|don'?t $DROP|do not $DROP|changed my mind about)[ :]+(?:the )?$T(?:(?: and | aur | & |, and )$T)*(?!\s*(?:,|and\b|aur\b|&)[ ,]*(?:(?:and|aur) )?(?:the )?$T)(?:[ ,]+(?:keep it|alone|as it is|as is))?""")
        val listed = Regex("""$T ?,? ?$""")
        /** "T mat hatana", "T ke alawa", "T should stay" */
        val after = Regex("""\b$SOFTENER(?:$T (?:and|aur|&) )*$T,? (?:ko )?(?:mat $DROP(?: kar\w*)?|$DROP mat(?: kar\w*)?|nahi (?:hatana|mitana|delete karna)|rehne do|rehne dena|ke alawa|ke siwa|chhod ke|chhod kar|chod ke|chod kar|except karke|keep it|(?:should )?stays?(?: put)?|remains|ko chhod ke)\b""")
        val remove = Regex("""\b(delete|remove|trash|clear|discard|erase|get rid of|hata (?:do|dena|de|dijiye)|hatao|mita (?:do|dena|de)|mitao)\b|\bbe (?:deleted|removed|cleared|trashed)\b|\b(?:want|get|need)\b.*\b(?:deleted|removed|cleared)\b""")
        val everything = Regex("""\b(all|each|every|everything|whole|entire|sab|saare|saari|saara|sabhi|poora|poori|baaki|har)\b""")
        val unread = Regex("""\b(not|don'?t|do not|never|without|avoid|except|excluding|other than|apart from|keep|leave|leaving|stay|stays|remains?|mat|nahi|rehne|alawa|siwa|chh?od|undo|cancel|instead)\b""")
    }
}
