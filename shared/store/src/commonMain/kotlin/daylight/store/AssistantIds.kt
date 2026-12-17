package daylight.store

/** Short IDs at the model boundary. The store names records with 36-character UUIDs, which cost about
 * 20 tokens each and look nothing like the short hex IDs the model was trained on. The prompt shows
 * each UUID as its first 10 hex digits and each learned suggestion ID as "m" and 4 hex digits, longer
 * only when two would clash or match text already in the prompt. Replies are mapped back before they
 * are parsed, so every target and safety check still works on real IDs. Both directions are derived
 * from the same input, so the prompt and its later check always agree. */
internal class AssistantIds private constructor(val prompt: String, private val real: Map<String, String>) {
    fun restore(reply: String): String =
        if (real.isEmpty()) reply else alias.replace(reply) { real[it.value] ?: it.value }

    companion object {
        private val uuid = Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        private val learned = Regex("\"(pattern/[^\"\\\\]*)\"")
        private val alias = Regex("(?<![0-9A-Za-z])(?:m[0-9a-f]{4,8}|[0-9a-f]{10,32})(?![0-9A-Za-z])")

        // FNV-1a: a small stable hash, the same on every platform.
        private fun hex(text: String): String {
            var h = 0x811c9dc5.toInt()
            for (ch in text) { h = (h xor ch.code) * 0x01000193 }
            return h.toUInt().toString(16).padStart(8, '0')
        }

        fun of(input: String): AssistantIds {
            val inUse = alias.findAll(input).mapTo(hashSetOf()) { it.value }
            val short = mutableMapOf<String, String>()
            fun pick(id: String, candidates: List<String>) {
                if (id in short) return
                candidates.firstOrNull { it !in inUse }?.let { short[id] = it; inUse += it }
            }
            for (id in uuid.findAll(input).map { it.value }) {
                val digits = id.filter { it != '-' }.lowercase()
                pick(id, listOf(10, 12, 16, 20, 32).map { digits.take(it) })
            }
            for (id in learned.findAll(input).map { it.groupValues[1] }) {
                val digits = hex(id)
                pick(id, listOf(4, 6, 8).map { "m" + digits.take(it) })
            }
            if (short.isEmpty()) return AssistantIds(input, emptyMap())
            val prompt = learned.replace(uuid.replace(input) { short[it.value] ?: it.value }) {
                short[it.groupValues[1]]?.let { s -> "\"$s\"" } ?: it.value
            }
            return AssistantIds(prompt, short.entries.associate { (id, s) -> s to id })
        }
    }
}
