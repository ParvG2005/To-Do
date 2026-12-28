package daylight.store

import kotlinx.serialization.json.*

/** "Move everything in Groceries to Friday except Milk", "Pocket money ka sab Saturday pe daal do": a request about
 * every task in a list it names. The model must see all of them. If they don't fit, the app says so; it never
 * shows some and lets the rest go unmentioned. */
internal object AssistantWholeList {
    // "All day" and "all good" name no tasks. "Whole" and "entire" are left out: "delete the entire Travel list"
    // is about the list itself.
    private val every = Regex("""\b(everything|every (task|item|thing|one|single)|each (task|item|one|of)|all(?! (day|good|set|right|purpose|night|the best)\b)|the rest|rest of|sab|sabhi|sabko|saara|saare|saari|sare|poora|poore|poori|baaki|baki)\b""")
    // A new task in the list, or a question about it, does not act on every task there.
    private val starts = Regex("""^(please )?(add|create|new|log|make an?|remind me to|note|jot)\b""")
    private val asks = Regex("""^(what|whats|why|how|which|when|where|who|is|are|should|do|does|did|was|were|have|has|show|list|tell me|kya|kyu|kyun|kaise|kab|kitna|kitne|kitni)\b|\b(kya|kitna|kitne|kitni)\b""")
    private val reopening = Regex("""\b(reopen|uncheck|untick|un tick)\b""")
    private val finished = Regex("""\b(finished|completed|done|ticked|checked off)\b""")
    private val finishing = Regex("""\b(mark|complete|finish|tick|check|set)\b""")

    private val alerts = Regex("""\b(alert\w*|remind\w*|notif\w*|alarm\w*|snooz\w*|ping\w*|nudge\w*|heads up|yaad)\b""")
    // Moving planned time by hours or minutes needs the blocks too; moving it to a day does not.
    private val blocks = Regex("""\b(block\w*|unblock\w*|slots?|sessions?|reserv\w*|unschedul\w*|calendar|earlier|later|hours?|hrs?|minutes?|mins?|ghant\w*)\b""")

    /** Whether the request is about its tasks' reminders, which must then never be left out. */
    fun aboutAlerts(texts: List<String>): Boolean = texts.any { alerts.containsMatchIn(words(it)) }

    /** The same for the time planned for its tasks. */
    fun aboutBlocks(texts: List<String>): Boolean = texts.any { blocks.containsMatchIn(words(it)) }

    /** [texts] are the request and, for a reply, the requests it answers. */
    fun asked(texts: List<String>): Boolean = texts.any { text ->
        val query = words(text)
        every.containsMatchIn(query) && !starts.containsMatchIn(query) && !asks.containsMatchIn(query)
    }

    /** Whether the tasks meant are the finished ones ("clear everything I've finished"), not the open ones. */
    fun finished(texts: List<String>): Boolean = texts.any { text ->
        val query = words(text)
        reopening.containsMatchIn(query) || finished.containsMatchIn(query) && !finishing.containsMatchIn(query)
    }

    /** The IDs of the tasks in [root] that a whole-list request covers; empty for any other request. */
    fun ids(root: JsonObject): Set<String> {
        fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.contentOrNull.orEmpty()
        val open = root["conversation"]?.jsonArray?.map { it.jsonObject }.orEmpty().takeLastWhile { it.text("outcome") == "clarify" }
        val texts = open.map { it.text("request") } + root.text("request")
        if (!asked(texts)) return emptySet()
        val context = root["context"]?.jsonObject ?: return emptySet()
        fun rows(key: String) = context[key]?.jsonArray?.map { it.jsonObject }.orEmpty()
        val lists = rows("lists").filter { list -> texts.any { named(it, list.text("name")) } }.mapTo(hashSetOf()) { it.text("id") }
        val done = finished(texts)
        return rows("tasks").filter { it.text("listId") in lists && (it["done"]?.jsonPrimitive?.booleanOrNull == true) == done }
            .mapTo(linkedSetOf()) { it.text("id") }
    }
}
