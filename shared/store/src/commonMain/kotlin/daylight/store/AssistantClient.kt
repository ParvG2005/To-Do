package daylight.store

import daylight.core.codec
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

/** What [AssistantClient.ask] produced.
 * [preview] is the same preview JSON [DaylightStore.assistantPreview] returns, so the screens render it unchanged.
 * [source] is "server" when the hosted model answered and "device" when the on-device parser did.
 * [notice] is a short line to show with the reply (for example "Offline · handled on this device"), or null. */
class AssistantResult(val preview: String, val source: String, val notice: String?)

/** Which tiers the server serves right now. [reachable] is false when the server could not be asked (no consent,
 * offline, error): then availability is unknown and [available] is empty. */
class AssistantAvailability(val reachable: Boolean, val available: List<AssistantTier>) {
    fun isAvailable(tier: AssistantTier): Boolean = tier in available
}


/** Why an [AssistantBackend] call could not produce an answer. */
enum class AssistantBackendError {
    /** The model could not be reached (no network, refused, timed out, broken stream). */
    OFFLINE,
    /** The prompt plus the reply ran past the model's window. */
    LIMIT,
    /** Too many requests; [AssistantBackendException.retryAfterSeconds] says when to try again, if known. */
    RATE_LIMITED,
    /** The model is not served right now (busy, not configured, or this install was refused). */
    UNAVAILABLE,
    /** The model started but did not finish a usable reply. */
    FAILED
}

class AssistantBackendException(val error: AssistantBackendError, val retryAfterSeconds: Int = -1) :
    Exception(error.name)

/**
 * Where the model runs. [AssistantClient.ask] only talks to this, so a hosted server ([AssistantServerBackend])
 * and a future on-device runtime are interchangeable. Every method blocks; [AssistantClient] calls it off the
 * main thread, one request at a time. Implementations throw [AssistantBackendException] for the cases it names;
 * any other exception is treated like [AssistantBackendError.OFFLINE].
 */
interface AssistantBackend {
    /** True when the model runs on this device (variant B): no server consent is needed and nothing leaves it. */
    val local: Boolean

    /** Whether [tier] can answer now. Throws when that can't be known (offline, rate limited). */
    @Throws(AssistantBackendException::class)
    fun available(tier: AssistantTier): Boolean

    /** Tokens in [prompt] (a fully rendered chat prompt, see [AssistantClient.render]) for [tier]'s tokenizer. */
    @Throws(AssistantBackendException::class)
    fun count(tier: AssistantTier, prompt: String): Int

    /** The reply to [prompt], constrained by the GBNF [grammar]; streamed pieces go to [onDelta] as they come. */
    @Throws(AssistantBackendException::class)
    fun generate(tier: AssistantTier, prompt: String, grammar: String, onDelta: (String) -> Unit): String
}

/**
 * Answers assistant requests with a model behind an [AssistantBackend], falling back to the on-device parser
 * when the model can't be used. It never answers with a different model than the tier asked for.
 *
 * Every call blocks and may do network I/O: call it off the main thread, one request at a time.
 * Nothing here logs request text, prompts, replies, grammars, keys or tokens.
 * Without [DaylightStore.assistantServerConsent] a server backend is never called; a [AssistantBackend.local]
 * backend needs no consent, since nothing leaves the device.
 */
class AssistantClient(private val store: DaylightStore, private val backend: AssistantBackend) {
    /** A client for the hosted server at [config], using the platform HTTP transport. */
    constructor(store: DaylightStore, config: AssistantServerConfig) :
        this(store, AssistantServerBackend(store, config, platformAssistantHttp()))

    /** A client for the hosted server at [config] over [http] (tests, custom transports). */
    constructor(store: DaylightStore, config: AssistantServerConfig, http: AssistantHttp) :
        this(store, AssistantServerBackend(store, config, http))

    /** Which tiers can answer now. Unknown (not reachable) without consent or when the backend can't say. */
    fun models(): AssistantAvailability = try {
        if (!allowed()) UNKNOWN
        else AssistantAvailability(true, AssistantTier.entries.filter { backend.available(it) })
    } catch (_: Exception) { UNKNOWN }

    /** [ask] with the stored [DaylightStore.assistantTier] and no streaming. */
    fun ask(request: String): AssistantResult = ask(request, store.assistantTier) {}

    /**
     * Answers [request] with [tier]. Sets [DaylightStore.assistantModel] to the tier's model first.
     * [onDelta] receives raw reply text as it streams (on the calling thread); it is progress only: always
     * render the returned [AssistantResult.preview], which may come from the device after streamed text.
     *
     * - No consent: the on-device parser answers; the backend is not called.
     * - Think not served yet: a clarify "Think is coming soon. Switch to Flash to keep going."
     * - Request or prompt too big for the model, or the reply ran out of room: the model's tooLong clarify.
     * - Rate limited: a clarify "Too many requests. Try again in a minute."
     * - Offline, timeout, 5xx, refused key/token, busy or a failed generation: the on-device parser answers with
     *   source "device" and notice "Offline · handled on this device".
     */
    fun ask(request: String, tier: AssistantTier, onDelta: (String) -> Unit): AssistantResult {
        store.assistantModel = tier.model
        if (!allowed()) return AssistantResult(store.assistantPreview(request), DEVICE, null)
        return try {
            if (!backend.available(tier)) {
                if (tier == AssistantTier.FLASH) throw AssistantBackendException(AssistantBackendError.UNAVAILABLE)
                return clarify("${tier.label} is coming soon. Switch to ${AssistantTier.FLASH.label} to keep going.")
            }
            // The same rendered prompt is counted once per request, however often the fitter asks.
            val counts = HashMap<String, Int>()
            var counted = false
            val messages = store.assistantModelMessages(request, tier.model.responseTokens) { candidate ->
                val prompt = render(candidate)
                counted = true
                counts.getOrPut(prompt) { backend.count(tier, prompt) }
            }
            if (messages == "[]") {
                // Nothing was counted: the request was turned away before any prompt existed (too long, refused,
                // private). The store explains why; no model is involved.
                return if (counted) clarify(store.assistantTooLong(request))
                else AssistantResult(store.assistantModelPreview(request, "", 5), DEVICE, null)
            }
            val grammar = store.assistantModelGrammar(messages, "gbnf")
            val reply = backend.generate(tier, render(messages), grammar, onDelta)
            AssistantResult(store.assistantModelPreview(request, reply.substringBefore("<|im_end|>"), 5),
                if (backend.local) LOCAL else SERVER, null)
        } catch (e: AssistantBackendException) {
            when (e.error) {
                AssistantBackendError.RATE_LIMITED -> clarify(TOO_MANY)
                AssistantBackendError.LIMIT -> clarify(store.assistantTooLong(request))
                else -> offline(request)
            }
        } catch (_: Exception) {
            offline(request)
        }
    }

    private fun allowed() = backend.local || store.assistantServerConsent

    private fun offline(request: String) =
        AssistantResult(store.assistantPreview(request), DEVICE, if (backend.local) MODEL_UNAVAILABLE else OFFLINE)

    private fun clarify(message: String): AssistantResult {
        // Same bookkeeping as a new preview: a proposal still on screen is replaced.
        store.assistantCancel()
        return AssistantResult(codec.encodeToString(AssistantPreview("", "clarify", message)), SERVER, null)
    }

    companion object {
        const val SERVER = "server"
        const val DEVICE = "device"
        /** A reply from a model running on this device ([AssistantBackend.local]). */
        const val LOCAL = "local"
        const val OFFLINE = "Offline · handled on this device"
        /** A local model that could not run (not loaded, out of memory): the rule parser answered instead. */
        const val MODEL_UNAVAILABLE = "Model unavailable · simple answer instead"
        const val TOO_MANY = "Too many requests. Try again in a minute."
        private val UNKNOWN = AssistantAvailability(false, emptyList())

        /** The chat prompt for messages from [DaylightStore.assistantModelMessages]: Qwen3 ChatML, thinking off. */
        fun render(messages: String): String {
            val turns = codec.parseToJsonElement(messages).jsonArray
            require(turns.size == 2)
            return buildString {
                for (turn in turns) {
                    val obj = turn.jsonObject
                    append("<|im_start|>").append(obj.getValue("role").jsonPrimitive.content).append('\n')
                    append(obj.getValue("content").jsonPrimitive.content).append("<|im_end|>\n")
                }
                append("<|im_start|>assistant\n<think>\n\n</think>\n\n")
            }
        }
    }
}
