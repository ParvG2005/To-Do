package daylight.store

import kotlinx.serialization.json.*

/** One finished exchange with the assistant, so a follow-up ("yes, add the rest", "make that one high
 * priority", "and the other two?") can be read against what was just asked and done. Only what the user
 * already saw is kept: their words, the reply's message and the titles of the proposed changes. */
internal data class AssistantTurn(
    val request: String, val outcome: String, val message: String = "", val changes: List<String> = emptyList(),
    /** For a proposal: proposed (still on screen), applied, or notApplied (cancelled or replaced). */
    val status: String? = null,
    /** Tasks an applied proposal created or changed. They are retrieved again for the next request. */
    val taskIds: Set<String> = emptySet(),
    val at: Long = 0,
) {
    fun json(detail: Boolean) = buildJsonObject {
        put("request", request); put("outcome", outcome)
        status?.let { put("status", it) }
        if (detail && message.isNotEmpty()) put("message", message.take(MESSAGE))
        if (detail && changes.isNotEmpty()) putJsonArray("changes") { changes.take(CHANGES).forEach { add(it) } }
    }

    companion object {
        /** A conversation goes quiet after this long; a later request starts fresh. */
        const val QUIET_MS = 15 * 60_000L
        const val MESSAGE = 200
        const val CHANGES = 8
        /** The small model has room for the last exchange only; the large one for the last three. */
        fun kept(model: AssistantModel) = if (model == AssistantModel.SMALL) 1 else 3
    }
}
