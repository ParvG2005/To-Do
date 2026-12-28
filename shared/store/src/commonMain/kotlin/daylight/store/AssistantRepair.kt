package daylight.store

import daylight.core.*
import kotlinx.serialization.json.*

/** Why an understood request can't be done, in words the user can act on. */
internal class AssistantReason(val text: String) : IllegalArgumentException(text)

/** Fixes the shape of a reply where the app knows for certain what is meant, and asks for what is missing. It never
 * guesses: a value comes from the request's own words or the store, or the user is asked. */
internal class AssistantRepair(private val scope: AssistantContext) {
    private val env = scope.env
    private val said = scope.said.joinToString(" . ")
    private val spoken = AssistantDates.spokenTimes(said)

    fun calls(input: Map<Int, AssistantCall>): Map<Int, AssistantCall> {
        val out = linkedMapOf<Int, AssistantCall>()
        val extra = mutableListOf<AssistantCall>()
        for ((index, call) in input) {
            val arguments = try { arguments(call) } catch (e: AssistantReason) { throw e } catch (_: Exception) { call.arguments }
            val fixed = AssistantCall(call.tool, arguments)
            val parts = if (call.tool == "completeTasks") days(fixed) else listOf(fixed)
            out[index] = parts.first()
            extra += parts.drop(1) // Last, so results such as "$1" keep their numbers.
        }
        extra.forEach { out[(out.keys.maxOrNull() ?: 0) + 1] = it }
        out.values.singleOrNull()?.let(::askWhen)
        return out
    }

    private fun arguments(call: AssistantCall): JsonObject = when (call.tool) {
        "logEntry" -> log(call.arguments)
        else -> JsonObject(call.arguments.mapValues { (key, value) -> times(key, value) })
    }

    private fun times(key: String, value: JsonElement): JsonElement = when (value) {
        is JsonArray -> JsonArray(value.map { times(key, it) })
        is JsonObject -> JsonObject((if (key == "alert" || key == "alerts") dated(value) else value).mapValues { (k, v) -> times(k, v) })
        is JsonPrimitive -> if (key == "time" && value.isString) JsonPrimitive(time(value.content)) else value
    }

    /** "Subah 8:20" is the morning. A reply with exactly the other half of the day is corrected. */
    private fun time(value: String): String {
        val hour = Regex("""([01]\d|2[0-3]):([0-5]\d)""").matchEntire(value)?.groupValues?.get(1)?.toInt() ?: return value
        val other = "${((hour + 12) % 24).toString().padStart(2, '0')}:${value.takeLast(2)}"
        return if (value !in spoken && other in spoken && value !in said) other else value
    }

    /** A reminder on its own date and time isn't tied to the deadline, whichever anchor the reply names. */
    private fun dated(alert: JsonObject): JsonObject {
        val own = "date" in alert && "time" in alert && alert.keys.none { it in setOf("epochMillis", "blockId", "daysBefore", "offsetMin") }
        return if (own) JsonObject(alert + ("anchor" to JsonPrimitive("none"))) else alert
    }

    /** Ticking tasks that repeat needs the day: the one named, else the one due. Each is then its own change. */
    private fun days(call: AssistantCall): List<AssistantCall> {
        if ("occurrenceId" in call.arguments) return listOf(call)
        val ids = call.arguments["ids"]?.jsonArray?.map { it.jsonPrimitive.content } ?: return listOf(call)
        val (series, single) = ids.partition { id -> scope.state.tasks[id]?.let(scope.state::seriesFor) != null }
        if (series.isEmpty()) return listOf(call)
        val repeats = series.map { id ->
            val day = scope.dayToTick(scope.state.seriesFor(scope.state.tasks.getValue(id))!!)
            AssistantCall(call.tool, JsonObject(call.arguments + ("ids" to JsonArray(listOf(JsonPrimitive(id)))) +
                (if (day == null) emptyMap() else mapOf("occurrenceId" to JsonPrimitive(day.id)))))
        }
        return (if (single.isEmpty()) emptyList() else
            listOf(AssistantCall(call.tool, JsonObject(call.arguments + ("ids" to JsonArray(single.map(::JsonPrimitive))))))) + repeats
    }

    private fun log(arguments: JsonObject): JsonObject {
        val tracker = scope.trackers[arguments["trackerId"]?.jsonPrimitive?.contentOrNull] ?: return arguments
        val fields = tracker.fields.filter { !it.hidden }.associateBy { it.id }
        var values = arguments["values"]?.jsonArray?.map { it.jsonObject } ?: return arguments
        fun JsonObject.field() = fields[get("fieldId")?.jsonPrimitive?.contentOrNull]
        fun JsonObject.text() = get("value")?.jsonPrimitive?.contentOrNull.orEmpty()
        values = values.map { v ->
            val f = v.field() ?: return@map v
            if (f.type == "time") return@map JsonObject(v + ("value" to JsonPrimitive(time(v.text()))))
            if (f.type != "single" && f.type != "multi") return@map v
            // One choice written as text, or by its name, is still that choice.
            val chosen = v["choices"]?.jsonArray?.map { it.jsonPrimitive.content }.orEmpty().ifEmpty { listOf(v.text()) }
            val options = chosen.map { c -> f.options.firstOrNull { it.id == c } ?: f.options.firstOrNull { it.name.equals(c, true) } }
            if (options.any { it == null }) throw AssistantReason("What’s the ${f.name.lowercase()}: ${names(f)}?")
            JsonObject(mapOf("fieldId" to JsonPrimitive(f.id), "choices" to JsonArray(options.map { JsonPrimitive(it!!.id) })))
        }
        // The app works these out itself, so only the times or amounts behind them can be logged.
        val given = values.mapNotNull { it.field()?.id }.toSet()
        for (f in values.mapNotNull { it.field() }.filter { it.type == "derived" }) if (!given.containsAll(f.inputs)) {
            val parts = f.inputs.mapNotNull { fields[it]?.name?.lowercase() }
            throw AssistantReason("${f.name} is worked out from ${parts.joinToString(" and ")}. What ${if (parts.size == 1) "was it" else "were they"}?")
        }
        values = values.filter { it.field()?.type != "derived" }
        // "Walk 40 min 4200 steps" names the type beside its amounts.
        val parts = said.split(clause).map(::words).filter { part -> values.any { v ->
            v.text().let { it.toDoubleOrNull() != null && " ${words(it)} " in " $part " } } }
        for (f in fields.values) if (f.type == "single" && f.required && f.defaultValue == null && f.id !in given)
            f.options.filter { o -> parts.any { named(it, o.name) } }.singleOrNull()?.let { o ->
                values = values + JsonObject(mapOf("fieldId" to JsonPrimitive(f.id), "choices" to JsonArray(listOf(JsonPrimitive(o.id)))))
            }
        return JsonObject(arguments + ("values" to JsonArray(values)))
    }

    private fun names(f: TrackField): String {
        val all = f.options.map { it.name }
        return if (all.size > 6) all.take(5).joinToString(", ") + " or another" else all.dropLast(1).joinToString(", ") + (if (all.size > 1) " or " else "") + all.last()
    }

    /** "Set a reminder to renew my card" says what but not when, and a task with no date would never remind anyone. */
    private fun askWhen(call: AssistantCall) {
        if (call.tool != "createTask" || !reminder.containsMatchIn(words(said))) return
        if (listOf("deadline", "alerts", "repeatRule", "prerequisites", "prerequisiteIds").any { key ->
                call.arguments[key].let { it != null && it != JsonNull && it != JsonArray(emptyList()) } }) return
        val title = call.arguments["title"]?.jsonPrimitive?.contentOrNull ?: return
        throw AssistantReason("When should I remind you about “$title”?")
    }

    private companion object {
        val reminder = Regex("""\b(remind (me|us)|(set|add|put|create) (a |the )?reminder|reminder (laga|set|daal)\w*|yaad (dila|kara)\w*)\b""")
        val clause = Regex("""[;!?]\s+|\.\s+|\s+(?:and|aur|also|plus)\s+""", RegexOption.IGNORE_CASE)
    }
}
