package daylight.core

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable

/** A heading in the template library. */
@Serializable data class TemplateCategory(val name: String, val icon: String)

data class BuiltInTemplate(val category: String, val template: Template)

/** The templates that ship with the app. An id never changes and is never reused; raise the version when the steps
 * change. A person's own copy is saved under the same id and wins, so an update can never overwrite it. */
object TemplateLibrary {
    val categories = listOf(
        TemplateCategory("Students", "graduationcap"), TemplateCategory("Hostel and independent living", "bed.double"),
        TemplateCategory("Professionals", "briefcase"), TemplateCategory("Finance", "indianrupeesign.circle"),
        TemplateCategory("Household", "house"), TemplateCategory("Personal development", "lightbulb"),
        TemplateCategory("Fitness and wellness", "figure.run"), TemplateCategory("Travel", "airplane"),
        TemplateCategory("Events", "gift"), TemplateCategory("Family", "person.2"),
        TemplateCategory("Life administration", "folder"), TemplateCategory("Business", "chart.bar")
    )

    val all: List<BuiltInTemplate> by lazy {
        val found = (studentTemplates() + hostelTemplates() + workTemplates() + moneyTemplates() + homeTemplates() +
            growthTemplates() + occasionTemplates()).groupBy { it.category }
        categories.flatMap { found[it.name].orEmpty() }
    }
    private val byId by lazy { all.associateBy { it.template.id } }
    fun find(id: String): BuiltInTemplate? = byId[id]
}

/** The day every built-in is written against. A template that counts back from a deadline has the deadline on it. */
private val dayZero = LocalDate(2001, 1, 1)
private fun day(offset: Int) = dayZero.shift(offset).toString()

/** How a step repeats, from the day it starts. [until] is the last day, counted like the others. */
internal class Every(val frequency: String, val weekdays: List<Int> = emptyList(), val monthDay: Int? = null,
                     val interval: Int = 1, val until: Int? = null, val skipWeekends: Boolean = false)

internal fun daily(until: Int? = null) = Every("daily", until = until)
internal fun workdays(until: Int? = null) = Every("daily", until = until, skipWeekends = true)
internal fun weekly(vararg days: Int, until: Int? = null, interval: Int = 1) =
    Every("weekly", days.toList(), until = until, interval = interval)
/** The day is always named and never past the 28th, so no month is skipped. */
internal fun monthly(day: Int, interval: Int = 1, until: Int? = null) =
    Every("monthly", monthDay = day, interval = interval, until = until)

internal const val SUN = 1
internal const val MON = 2
internal const val TUE = 3
internal const val WED = 4
internal const val THU = 5
internal const val FRI = 6
internal const val SAT = 7

/** Writes one template as a tree of steps. Days count from the start, or are negative and count back from a deadline. */
internal class TemplateSteps(private val tags: List<String>) {
    val tasks = mutableListOf<Task>()
    val links = mutableListOf<Dependency>()
    private var parent: String? = null

    /** Work on day [on], at [at] for [mins]; finished by day [due], at [by]. [remind] is minutes before timed work, or
     * 9 AM on the day itself for work without a time. [warn] is days before the deadline, at 9 AM. [after] names the
     * keys this step waits for. */
    fun step(key: String, title: String, on: Int? = null, at: String? = null, mins: Int = 30, days: Int = 1,
             due: Int? = null, by: String? = null, remind: Int? = null, warn: Int? = null, priority: String = "none",
             after: String = "", every: Every? = null, notes: String = "", steps: TemplateSteps.() -> Unit = {}) {
        val block = on?.let { WorkBlock("work", day(it), at, durationMin = mins, days = days) }
        val alerts = listOfNotNull(
            remind?.let { if (at == null) Alert("start", "block", "work", time = "09:00") else Alert("start", "block", "work", offsetMin = -it) },
            warn?.let { Alert("due", "deadline", daysBefore = it, time = "09:00") })
        val rule = every?.let { RepeatRule(it.frequency, day(on!!), it.interval, it.weekdays, it.monthDay,
            until = it.until?.let(::day), skipWeekends = it.skipWeekends) }
        tasks += Task(key, title, notes, priority = priority, parentId = parent, order = tasks.count { it.parentId == parent },
            tags = if (on == null && due == null && parent != null) emptyList() else tags,
            deadline = due?.let { Deadline(day(it), by) }, blocks = listOfNotNull(block), repeatRule = rule, alerts = alerts)
        after.split(' ').filter { it.isNotEmpty() }.forEach { links += Dependency(it, key) }
        val outer = parent
        parent = key
        steps()
        parent = outer
    }

    /** A plain checklist under the current step. */
    fun items(vararg titles: String) = titles.forEach { step("$parent-${tasks.count { t -> t.parentId == parent } + 1}", it) }
}

/** [due] is the day the whole template ends, 0 for one that counts back from its deadline, null for a routine. */
internal fun template(category: String, id: String, name: String, icon: String, summary: String, tags: String,
                      due: Int?, priority: String = "none", tracker: String? = null, version: Int = 1, notes: String = "",
                      warn: Int? = null, steps: TemplateSteps.() -> Unit): BuiltInTemplate {
    val written = TemplateSteps(tags.split(' '))
    written.step("root", name, due = due, priority = priority, notes = notes, warn = warn, steps = steps)
    return BuiltInTemplate(category, Template(id, name, written.tasks, written.links, day(0),
        summary = summary, icon = icon, tracker = tracker, version = version))
}
