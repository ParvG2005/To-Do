package daylight.store

/** The assistant option the person picks. [id] is what the server calls the model; [label] is shown as is.
 * Flash answers with the small model. Think uses the large model and stays "Coming soon" until the server
 * reports it available. A tier is never swapped for another one behind the person's back. */
enum class AssistantTier(val id: String, val label: String, val model: AssistantModel) {
    FLASH("flash", "Flash", AssistantModel.SMALL),
    THINK("think", "Think", AssistantModel.LARGE);

    companion object {
        /** The tier with [id], or null for an unknown id. */
        fun fromId(id: String): AssistantTier? = entries.firstOrNull { it.id == id }
    }
}
