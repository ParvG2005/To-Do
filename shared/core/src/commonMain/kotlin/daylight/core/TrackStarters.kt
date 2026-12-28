package daylight.core

import kotlinx.serialization.Serializable

/** A heading in the New tracker window and the starters under it. Never saved on a tracker. */
@Serializable data class StarterGroup(val name: String, val icon: String, val kinds: List<String>)

/** Starter IDs are scoped to one schema. Editing a copy never changes a previous tracker. */
object TrackStarters {
    private fun field(id: String, name: String, type: String, unit: String = "", optional: Boolean = false,
                      options: String = "", role: String? = null, hidden: Boolean = false) =
        TrackField(id, name, type, !optional, unit, options = options.split('|').filter { it.isNotBlank() }
            .map { TrackOption(it.lowercase().replace(' ', '-'), it) }, role = role, hidden = hidden)
    private fun choice(id: String, name: String, options: String = "", optional: Boolean = false, role: String? = null) =
        field(id, name, "single", options = options, optional = optional, role = role)
    private fun duration(optional: Boolean = false) = field("duration", "Duration", "duration", "min", optional)
    private fun note(name: String = "Note") = field("note", name, "text", optional = true)
    private fun starter(kind: String?, name: String, icon: String, color: String, fields: List<TrackField>,
                        goal: TrackGoal? = null, privateByDefault: Boolean = false) =
        Tracker(name = name, fields = fields, starterKind = kind, icon = icon, color = color,
            isPrivate = privateByDefault, goal = goal)

    /** Every starter except Custom, which is offered on its own as "Build your own". */
    val groups = listOf(
        StarterGroup("Health & body", "heart", listOf("water", "food", "sleep", "weight", "medication", "period")),
        StarterGroup("Movement & mind", "figure.run", listOf("fitness", "meditation", "mood")),
        StarterGroup("Learning & hobbies", "book", listOf("reading", "hobby")),
        StarterGroup("Money", "creditcard", listOf("spending"))
    )

    fun all(day: String) = listOf(
        starter("hobby", "Hobby", "paintpalette", "purple",
            listOf(duration(), note("Session notes"), choice("focus", "Focus", optional = true)), TrackGoal("day", 20.0, "duration")),
        starter("fitness", "Fitness", "figure.run", "moss",
            listOf(choice("workout", "Workout type", "Run|Walk|Cycle|Strength|Yoga|Swim|Other"), duration(),
                field("sets", "Sets", "count", optional = true), field("reps", "Reps", "count", optional = true),
                field("weight", "Weight", "number", "kg", true), field("steps", "Steps", "count", optional = true)),
            TrackGoal("week", 3.0)),
        starter("period", "Cycle", "drop", "rose", listOf(
            choice("flow", "Flow", "None|Spotting|Light|Medium|Heavy", role = "periodFlow"),
            field("symptoms", "Symptoms", "multi", optional = true, options = "Cramps|Headache|Bloating|Fatigue|Acne|Tenderness"),
            field("mood", "Mood", "scale", optional = true), note("Notes")), privateByDefault = true),
        starter("food", "Food", "fork.knife", "olive", listOf(
            choice("meal", "Meal", "Breakfast|Lunch|Dinner|Snack"), field("items", "Items", "text"),
            field("calories", "Calories", "number", "kcal", true, hidden = true),
            field("hunger", "Hunger before", "scale", optional = true), field("fullness", "Fullness after", "scale", optional = true))),
        starter("water", "Water", "waterbottle", "blue", listOf(field("amount", "Amount", "count", "glasses")),
            TrackGoal("day", 8.0, "amount")),
        starter("sleep", "Sleep", "bed.double", "teal", listOf(field("bed", "Bedtime", "time"),
            field("wake", "Wake time", "time"), field("quality", "Quality", "scale", optional = true),
            duration().copy(type = "derived", formula = "elapsed", inputs = listOf("bed", "wake"))), TrackGoal("day", 420.0, "duration")),
        starter("mood", "Mood", "face.smiling", "purple", listOf(field("rating", "Rating", "scale"),
            field("tags", "Tags", "multi", optional = true, options = "Calm|Happy|Tired|Stressed|Anxious|Energetic"), note()),
            TrackGoal("day", 1.0), true),
        starter("medication", "Medication", "pills", "slate", listOf(field("dose", "Dose", "number", "mg"),
            field("taken", "Taken", "yesNo", role = "medicationTaken"),
            field("time", "Time", "time", role = "scheduledTime")), privateByDefault = true)
            .copy(repeatRule = RepeatRule(startDate = day, frequency = "daily", times = listOf("09:00")),
                alerts = listOf(Alert(id = "dose", anchor = "occurrence"))),
        starter("weight", "Weight", "scalemass", "moss", listOf(field("weight", "Weight", "number", "kg"),
            field("waist", "Waist", "number", "cm", true), field("hips", "Hips", "number", "cm", true),
            field("fat", "Body fat", "number", "%", true)), privateByDefault = true),
        starter("reading", "Reading", "book", "olive", listOf(choice("book", "Book"),
            field("pages", "Pages", "count", optional = true), duration(true).copy(name = "Minutes"),
            field("finished", "Finished", "yesNo", optional = true)), TrackGoal("day", 20.0, "pages")),
        starter("meditation", "Meditation", "brain.head.profile", "teal", listOf(duration(),
            choice("type", "Type", "Breathing|Body scan|Guided|Unguided|Other", true)), TrackGoal("day", 10.0, "duration")),
        starter("spending", "Spending", "creditcard", "slate", listOf(field("amount", "Amount", "number"),
            choice("category", "Category", "Food|Transport|Shopping|Bills|Fun|Health|Other"), note())),
        starter(null, "Custom", "square.grid.2x2", "blue", emptyList())
    )
}
