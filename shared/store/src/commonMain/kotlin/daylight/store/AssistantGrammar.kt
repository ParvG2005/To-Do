package daylight.store

import kotlinx.serialization.json.*

/** The replies one model prompt can be answered with, for constrained decoding.
 * It follows the trained shape exactly: compact JSON, keys in sorted order, `propose`
 * with 1 to 16 commands and an empty message, any other outcome with no commands and a
 * message. Every ID is one the prompt showed, or a `$N` reference. Runtimes mask tokens
 * with it, so a reply always parses; the app still checks every command afterwards. */
internal class AssistantGrammar private constructor(private val ids: List<String>) {
    /** For llguidance (LiteRT-LM): one regular expression for the whole reply. */
    val regex: String by lazy { regexOf(reply()) }

    /** For llama.cpp: GBNF, with one rule per tool, object and shared value. */
    val gbnf: String by lazy {
        val rules = linkedMapOf<String, String>()
        val named = hashMapOf<String, Named>()
        val root = gbnfOf(reply(), rules, named)
        buildString {
            append("root ::= ").append(root).append('\n')
            for ((name, body) in rules) append(name).append(" ::= ").append(body).append('\n')
            for ((name, body) in RULES) append(name).append(" ::= ").append(body).append('\n')
        }
    }

    private sealed interface G
    private data class Lit(val text: String) : G
    private data class Seq(val parts: List<G>) : G
    private data class Alt(val options: List<G>) : G
    private data class Opt(val part: G) : G
    private data class Rep(val part: G, val max: Int) : G
    /** A shared value: [regex] inlined for llguidance, [rule] referenced in GBNF. */
    private data class Atom(val rule: String, val regex: String) : G
    /** Inlined in the regex, its own rule in GBNF. */
    private class Named(val name: String, val body: G) : G

    private sealed interface V
    private data object IdRef : V
    private data object NewId : V
    private data class Str(val atom: Atom) : V
    private data class Many(val item: V, val max: Int = 16, val empty: Boolean = true) : V
    private class Obj(val fields: List<Field>) : V
    private data class Field(val name: String, val value: V, val required: Boolean)

    private val idValue = Named("id", Seq(listOf(Lit("\""), Alt(ids.map(::Lit) + REF), Lit("\""))))
    private val newIdValue = Named("newid-value", Seq(listOf(Lit("\""), Alt(ids.map(::Lit) + NEW_ID), Lit("\""))))
    private val objects = HashMap<Obj, Named>()

    private fun reply(): G {
        fun tool(name: String, args: Obj) =
            Named("tool-$name", Seq(listOf(Lit("{\"arguments\":"), value(args), Lit(",\"tool\":\"$name\"}"))))
        val command = Named("command", Alt(TOOLS.map { (name, args) -> tool(name, args) }))
        // Navigation changes nothing, so it is only ever the last command: alone, or after up to 15 changes.
        val navigate = tool(AssistantNavigation.TOOL, NAVIGATE)
        val changes = Seq(listOf(command, Rep(Seq(listOf(Lit(","), command)), 15), Opt(Seq(listOf(Lit(","), navigate)))))
        return Alt(listOf(
            Seq(listOf(Lit("{\"commands\":[],\"message\":"), MESSAGE,
                Lit(",\"outcome\":\""), Alt(listOf(Lit("answer"), Lit("clarify"), Lit("refuse"), Lit("unchanged"))),
                Lit("\",\"requiresConfirmation\":false}"))),
            // A proposal's message is empty, or one short line when a large job is split into batches.
            Seq(listOf(Lit("{\"commands\":["), Alt(listOf(changes, navigate)),
                Lit("],\"message\":"), Alt(listOf(Lit("\"\""), TEXT)),
                Lit(",\"outcome\":\"propose\",\"requiresConfirmation\":"), BOOL, Lit("}"))),
        ))
    }

    private fun value(v: V): G = when (v) {
        IdRef -> idValue
        NewId -> newIdValue
        is Str -> v.atom
        is Many -> {
            val item = value(v.item)
            val filled = Seq(listOf(Lit("["), item, Rep(Seq(listOf(Lit(","), item)), v.max - 1), Lit("]")))
            if (v.empty) Alt(listOf(Lit("[]"), filled)) else filled
        }
        // Name an object only after its nested objects, so every name is unique.
        is Obj -> objects[v] ?: objectOf(v).let { body -> Named("object-${objects.size + 1}", body).also { objects[v] = it } }
    }

    private fun objectOf(v: Obj): G {
        val fields = v.fields.sortedBy { it.name }
        if (fields.isEmpty()) return Lit("{}")
        val pairs = fields.map { Seq(listOf(Lit("\"${it.name}\":"), value(it.value))) }
        // first(i): the fields from i on, where the first one written takes no comma.
        // An object with no required field still needs one, so it is never empty.
        fun rest(i: Int): List<G> = (i until fields.size).map { j ->
            val comma = Seq(listOf(Lit(","), pairs[j]))
            if (fields[j].required) comma else Opt(comma)
        }
        fun first(i: Int): G {
            val taken = Seq(listOf(pairs[i]) + rest(i + 1))
            if (fields[i].required || i == fields.lastIndex) return taken
            return Alt(listOf(taken, first(i + 1)))
        }
        return Seq(listOf(Lit("{"), first(0), Lit("}")))
    }

    private fun regexOf(g: G): String = when (g) {
        is Lit -> g.text.map { if (it in REGEX_META) "\\$it" else it.toString() }.joinToString("")
        is Seq -> g.parts.joinToString("") { regexOf(it) }
        is Alt -> g.options.joinToString("|", "(?:", ")") { regexOf(it) }
        is Opt -> "(?:${regexOf(g.part)})?"
        is Rep -> "(?:${regexOf(g.part)}){0,${g.max}}"
        is Atom -> "(?:${g.regex})"
        is Named -> regexOf(g.body)
    }

    private fun gbnfOf(g: G, rules: MutableMap<String, String>, named: MutableMap<String, Named>): String = when (g) {
        is Lit -> "\"" + g.text.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        is Seq -> g.parts.joinToString(" ") { gbnfOf(it, rules, named) }
        is Alt -> g.options.joinToString(" | ", "(", ")") { gbnfOf(it, rules, named) }
        is Opt -> "(${gbnfOf(g.part, rules, named)})?"
        is Rep -> "(${gbnfOf(g.part, rules, named)}){0,${g.max}}"
        is Atom -> g.rule
        is Named -> g.name.also {
            check(named.getOrPut(it) { g } === g) { "Rule $it names two grammars" }
            if (it !in rules) { rules[it] = ""; rules[it] = gbnfOf(g.body, rules, named) }
        }
    }

    companion object {
        private const val REGEX_META = "\\.^$|?*+()[]{}"
        private const val CHAR = """[^"\\\x00-\x1f]|\\["\\/bfnrt]|\\u[0-9a-fA-F]{4}"""
        private const val GBNF_CHAR = """[^"\\\x00-\x1f] | "\\" ["\\/bfnrt] | "\\u" [0-9a-fA-F]{4}"""

        private fun text(name: String, min: Int, max: Int) =
            Atom(name, "\"(?:$CHAR){$min,$max}\"") to "\"\\\"\" char{$min,$max} \"\\\"\""
        private val strings = listOf(
            text("message", 1, 600), text("text", 1, 300), text("note", 0, 500), text("tag", 1, 60))
        private val MESSAGE = strings[0].first
        private val TEXT = strings[1].first
        private val NOTE = strings[2].first
        private val TAG = strings[3].first
        private val DATE = Atom("date", "\"20[2-9][0-9]-(?:0[1-9]|1[0-2])-(?:0[1-9]|[12][0-9]|3[01])\"")
        private val TIME = Atom("time", "\"(?:[01][0-9]|2[0-3]):[0-5][0-9]\"")
        private val ZONE = Atom("zone", "\"(?:UTC|[A-Z][A-Za-z_]{1,20}(?:/[A-Za-z0-9_+-]{1,30}){1,2})\"")
        private val WORD = Atom("word", "\"[a-z][a-zA-Z0-9._-]{0,39}\"")
        private val INT = Atom("int", "-?(?:0|[1-9][0-9]{0,12})")
        private val NUM = Atom("num", "-?(?:0|[1-9][0-9]{0,8})(?:\\.[0-9]{1,4})?")
        private val BOOL = Atom("bool", "true|false")
        private val REF = Atom("ref", "\\$(?:[1-9]|1[0-6])")
        private val NEW_ID = Atom("newid", "[0-9a-z_]{1,24}")

        private val RULES = listOf(
            "char" to GBNF_CHAR,
            "message" to strings[0].second, "text" to strings[1].second,
            "note" to strings[2].second, "tag" to strings[3].second,
            "date" to "\"\\\"20\" [2-9] [0-9] \"-\" (\"0\" [1-9] | \"1\" [0-2]) \"-\" (\"0\" [1-9] | [12] [0-9] | \"3\" [01]) \"\\\"\"",
            "time" to "\"\\\"\" ([01] [0-9] | \"2\" [0-3]) \":\" [0-5] [0-9] \"\\\"\"",
            "zone" to "\"\\\"\" (\"UTC\" | [A-Z] [A-Za-z_]{1,20} (\"/\" [A-Za-z0-9_+-]{1,30}){1,2}) \"\\\"\"",
            "word" to "\"\\\"\" [a-z] [a-zA-Z0-9._-]{0,39} \"\\\"\"",
            "int" to "\"-\"? (\"0\" | [1-9] [0-9]{0,12})",
            "num" to "\"-\"? (\"0\" | [1-9] [0-9]{0,8}) (\".\" [0-9]{1,4})?",
            "bool" to "\"true\" | \"false\"",
            "ref" to "\"$\" ([1-9] | \"1\" [0-6])",
            "newid" to "[0-9a-z_]{1,24}",
        )

        private fun enum(vararg values: String) = Str(Atom(values.joinToString(" | ", "(", ")") { "\"\\\"$it\\\"\"" },
            values.joinToString("|", "\"(?:", ")\"")))
        private fun req(name: String, v: V) = Field(name, v, true)
        private fun opt(name: String, v: V) = Field(name, v, false)
        private fun obj(vararg f: Field) = Obj(f.toList())
        private val id = IdRef
        private val idList = Many(IdRef, empty = false)
        private val text = Str(TEXT)
        private val note = Str(NOTE)
        private val word = Str(WORD)
        private val date = Str(DATE)
        private val time = Str(TIME)
        private val zone = Str(ZONE)
        private val int = Str(INT)
        private val bool = Str(BOOL)
        private val tags = Many(Str(TAG))
        private val priority = enum("none", "low", "medium", "high")
        private val scope = enum("one", "future", "all")
        private val deadline = obj(req("date", date), opt("time", time), opt("zone", zone))
        private val block = obj(opt("id", id), req("date", date), opt("time", time), opt("zone", zone),
            opt("durationMin", int), opt("days", int))
        private val rule = obj(req("frequency", enum("daily", "weekly", "monthly", "yearly")), req("startDate", date),
            opt("interval", int), opt("weekdays", Many(int, 7)), opt("monthDay", int), opt("nth", int),
            opt("times", Many(time, 12)), opt("until", date), opt("count", int), opt("zone", zone),
            opt("pauses", Many(obj(req("start", date), opt("end", date)), 4)), opt("skipWeekends", bool))
        // A one-off reminder (anchor "none") names a local date and time; the app resolves the instant.
        private val alert = obj(opt("id", id), opt("anchor", enum("deadline", "block", "occurrence", "none")),
            opt("blockId", id), opt("offsetMin", int), opt("daysBefore", int), opt("date", date), opt("time", time),
            opt("zone", zone))
        // A tracker made earlier in the same reply has fields the prompt never showed, named by the model
        // ("pages"), so a field may be a shown ID or a new one. The store checks it against the tracker's fields.
        private val value = obj(req("fieldId", NewId), opt("value", note), opt("choices", Many(NewId)))
        private val field = obj(req("id", NewId), req("name", text),
            req("type", enum("number", "duration", "time", "yesNo", "count", "scale", "single", "multi", "text", "derived")),
            opt("required", bool), opt("unit", text), opt("displayUnit", text),
            opt("options", Many(obj(req("id", NewId), req("name", text)))), opt("hidden", bool), opt("role", word),
            opt("formula", word), opt("inputs", Many(NewId, 8)), opt("defaultValue", text))
        private val goal = obj(req("period", word), req("target", Str(NUM)), opt("fieldId", NewId), opt("atMost", bool),
            opt("start", date), opt("end", date), opt("rangeId", id))
        private val tracker = obj(opt("id", NewId), req("name", text), req("fields", Many(field, 12)), opt("icon", word),
            opt("color", word), opt("checkIn", enum("auto", "pinned", "hidden")), opt("goal", goal), opt("repeatRule", rule),
            opt("alerts", Many(alert, 8)), opt("archived", bool))

        /** The tools the model is trained on, with the app's argument names. Private, permanent-delete,
         * forget-all and health-import commands are absent, like `confirmed` and `isPrivate`. */
        private val TOOLS: List<Pair<String, Obj>> = listOf(
            "addDependency" to obj(req("from", id), req("to", id)),
            "alertDefaults" to obj(opt("timedMin", int), opt("dateTime", time), opt("blockMin", int), opt("allDayTime", time),
                opt("urgent", bool), opt("quiet", bool), opt("quietFrom", time), opt("quietTo", time), opt("banner", bool),
                opt("recurringMin", int)),
            "applyTemplate" to obj(req("id", id), opt("listId", id), opt("anchor", date)),
            "completeTasks" to obj(req("ids", idList), req("done", bool), opt("overrideBlocked", bool), opt("occurrenceId", id)),
            "createList" to obj(req("name", text), opt("color", word), opt("icon", word)),
            "createTask" to obj(req("title", text), opt("listId", id), opt("parentId", id), opt("notes", note),
                opt("links", Many(text, 8)), opt("tags", tags), opt("priority", priority), opt("deadline", deadline),
                opt("steps", Many(text, 24)), opt("block", block), opt("repeatRule", rule), opt("suggestionId", id),
                opt("alerts", Many(alert, 8))),
            "deleteAlert" to obj(req("id", id), req("alertId", id)),
            "deleteBlock" to obj(req("id", id), req("blockId", id), opt("occurrenceId", id), opt("scope", scope)),
            "deleteEntry" to obj(req("id", id)),
            "deleteList" to obj(req("id", id)),
            "deleteRange" to obj(req("id", id)),
            "deleteTag" to obj(req("name", Str(TAG))),
            "deleteTasks" to obj(req("ids", idList)),
            "deleteTemplate" to obj(req("id", id)),
            "deleteTracker" to obj(req("id", id)),
            "dismissSuggestion" to obj(req("id", id)),
            "editBlock" to obj(req("id", id), req("block", block), opt("occurrenceId", id), opt("scope", scope)),
            "editList" to obj(req("id", id), opt("name", text), opt("color", word), opt("icon", word),
                opt("archived", bool), opt("index", int)),
            "editMemory" to obj(req("id", id), opt("pinned", bool), opt("muted", bool), opt("name", text), opt("listId", id),
                opt("priority", priority), opt("tags", tags), opt("steps", Many(text, 24)), opt("durationMin", int),
                opt("timeOfDay", time), opt("weekdays", Many(int, 7)), opt("repeatRule", rule), opt("clear", Many(word, 8)),
                opt("alerts", Many(alert, 8))),
            "editOccurrence" to obj(req("id", id), req("occurrenceId", id),
                req("status", enum("open", "done", "skipped", "canceled", "postponed")), opt("start", deadline),
                opt("deadline", deadline), opt("overrideBlocked", bool)),
            "editTask" to obj(req("id", id), opt("title", text), opt("notes", note), opt("links", Many(text, 8)),
                opt("tags", tags), opt("priority", priority), opt("deadline", deadline), opt("clearDeadline", bool)),
            "excuseDays" to obj(req("start", date), req("end", date), opt("trackerId", id), opt("note", text)),
            "linkTracker" to obj(req("taskId", id), opt("trackerId", id), opt("values", Many(value, 12))),
            "logEntry" to obj(req("trackerId", id), opt("values", Many(value, 12)), opt("id", id), opt("at", int),
                opt("occurrenceId", id), opt("alertId", id), opt("quick", bool)),
            "moveTasks" to obj(req("ids", idList), opt("listId", id), opt("parentId", id), opt("index", int)),
            "pauseSeries" to obj(req("id", id), req("paused", bool)),
            "redo" to obj(),
            "removeDependency" to obj(req("from", id), req("to", id)),
            "removeExcuse" to obj(req("id", id)),
            "renameTag" to obj(req("name", Str(TAG)), req("newName", Str(TAG))),
            "renameTemplate" to obj(req("id", id), req("name", text)),
            "restore" to obj(req("id", id), opt("moreIds", idList)),
            "saveAlert" to obj(req("id", id), req("alert", alert)),
            "savePreset" to obj(req("id", id)),
            "saveRange" to obj(req("name", text), opt("id", id), opt("start", date), opt("end", date),
                opt("rollingDays", int), opt("listId", id), opt("tag", Str(TAG)), opt("order", int)),
            "saveTemplate" to obj(req("id", id), opt("name", text)),
            "saveTracker" to obj(req("tracker", tracker)),
            "scheduleBlocks" to obj(req("ids", idList), req("block", block)),
            "scheduleTasks" to obj(req("ids", idList), opt("deadline", deadline)),
            "setReady" to obj(req("id", id), req("enabled", bool)),
            "setRepeat" to obj(req("id", id), opt("repeatRule", rule), opt("occurrenceId", id), opt("scope", enum("future", "all"))),
            "settings" to obj(opt("appearance", enum("system", "dark", "light")), opt("firstWeekday", int),
                opt("timeFormat", enum("system", "12", "24")), opt("lockDelay", int), opt("capacity", Many(int, 7)),
                opt("pauseLearning", bool)),
            "tagTasks" to obj(req("ids", idList), req("tags", tags)),
            "undo" to obj(),
        )

        /** Opens a screen. Not a store command, so it is kept apart from [TOOLS]. */
        private val NAVIGATE = obj(req("screen", enum(*AssistantNavigation.screens.toTypedArray())), opt("id", id),
            opt("period", enum(*AssistantNavigation.periods.toTypedArray())), opt("date", date))

        /** The tool and argument names, for checking against the command codec. */
        internal val toolFields: Map<String, Set<String>> get() = TOOLS.associate { (n, o) -> n to o.fields.mapTo(hashSetOf()) { it.name } }

        private val idKey = Regex("^(id|ids|from|to|[a-z]+Ids?)$")

        /** Build from the messages the model was given (short IDs included). */
        fun of(messages: String): AssistantGrammar {
            val user = Json.parseToJsonElement(messages).jsonArray.last { it.jsonObject["role"]?.jsonPrimitive?.content == "user" }
            val input = Json.parseToJsonElement(user.jsonObject.getValue("content").jsonPrimitive.content).jsonObject
            val found = linkedSetOf<String>()
            fun walk(e: JsonElement, key: String?) {
                when (e) {
                    is JsonObject -> e.forEach { (k, v) -> walk(v, k) }
                    is JsonArray -> e.forEach { walk(it, key) }
                    is JsonPrimitive -> if (e.isString && key != null && idKey.matches(key) && e.content.isNotEmpty() &&
                        e.content.none { it == '"' || it == '\\' || it < ' ' }) found += e.content
                }
            }
            input["context"]?.let { walk(it, null) }
            // Longest first, so a regex engine never stops at an ID that prefixes another.
            return AssistantGrammar(found.sortedByDescending { it.length })
        }
    }
}
