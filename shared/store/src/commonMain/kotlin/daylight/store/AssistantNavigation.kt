package daylight.store

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.*

/** Where the app should go after an assistant reply. It changes no data, so it needs no review:
 * a reply that only navigates opens the screen at once, and one with changes opens it after they apply.
 * [id] names a list, task or tracker; [period] and [date] only apply to the Plan tab. */
@Serializable data class AssistantDestination(
    val screen: String, val id: String = "", val period: String = "", val date: String = ""
)

internal object AssistantNavigation {
    const val TOOL = "navigate"
    val screens = listOf(
        "today", "inbox", "lists", "list", "plan", "track", "tracker", "task",
        "settings", "trash", "archive", "templates", "tags", "memory", "search",
    )
    val periods = listOf("day", "week", "month")
    private val withId = setOf("list", "task", "tracker")

    /** Check a navigate call against the candidates the prompt showed. A destination is never a private,
     * deleted or unseen item, and never a `$N` result: a screen for something not yet created can't open. */
    fun destination(call: AssistantCall, scope: AssistantContext): AssistantDestination {
        val args = call.arguments
        require(call.tool == TOOL && args.keys.all { it in setOf("screen", "id", "period", "date") })
        fun text(key: String) = args[key]?.let { require(it is JsonPrimitive && it.isString); it.content }.orEmpty()
        val screen = text("screen")
        val id = text("id")
        val period = text("period")
        val date = text("date")
        require(screen in screens)
        if (screen in withId) {
            val state = scope.state
            require(when (screen) {
                "list" -> id in scope.lists && state.lists[id]?.let { !it.isPrivate && it.deletedAt == null } == true
                "task" -> id in scope.tasks && state.tasks[id]?.deletedAt == null
                else -> id in scope.trackers && state.trackers[id]?.let { !it.isPrivate && it.deletedAt == null } == true
            })
        } else require(id.isEmpty())
        if (screen == "plan") {
            require(period.isEmpty() || period in periods)
            if (date.isNotEmpty()) LocalDate.parse(date)
        } else require(period.isEmpty() && date.isEmpty())
        return AssistantDestination(screen, id, period, date)
    }

    fun call(screen: String, id: String = "", period: String = "", date: String = "") = AssistantCall(TOOL, buildJsonObject {
        put("screen", screen)
        if (id.isNotEmpty()) put("id", id)
        if (period.isNotEmpty()) put("period", period)
        if (date.isNotEmpty()) put("date", date)
    })
}
