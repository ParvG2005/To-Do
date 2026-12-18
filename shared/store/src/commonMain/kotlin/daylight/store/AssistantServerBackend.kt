package daylight.store

import daylight.core.codec
import kotlinx.serialization.json.*
import kotlin.concurrent.Volatile
import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * The hosted Daylight assistant (API v1) as an [AssistantBackend].
 *
 * Holds this install's identity: a random install id created once, and an install token obtained with the
 * build's beta key, stored on the device and renewed when less than a day is left. A 401 re-installs once per
 * call, then gives up. Model availability is cached for five minutes. Nothing is logged.
 */
class AssistantServerBackend(
    private val store: DaylightStore,
    private val config: AssistantServerConfig,
    private val http: AssistantHttp
) : AssistantBackend {
    private val base = config.baseUrl.trim().trimEnd('/')
    @Volatile private var cached: Set<String>? = null
    @Volatile private var cachedAt = 0L

    override val local: Boolean get() = false

    private fun nowMillis() = store.env.now().toEpochMilliseconds()

    override fun available(tier: AssistantTier): Boolean = tier.id in served()

    override fun count(tier: AssistantTier, prompt: String): Int {
        val body = buildJsonObject { put("model", tier.id); put("prompt", prompt) }.toString()
        val response = authorized({ request("POST", "/v1/count", it, body, SHORT_READ_MS) }, ::send)
        val count = (json(response.body)["count"] as? JsonPrimitive)?.intOrNull
        return count?.takeIf { it > 0 } ?: throw failure(AssistantBackendError.FAILED)
    }

    override fun generate(tier: AssistantTier, prompt: String, grammar: String, onDelta: (String) -> Unit): String {
        val body = buildJsonObject { put("model", tier.id); put("prompt", prompt); put("grammar", grammar) }.toString()
        val reply = StringBuilder()
        var outcome: String? = null
        authorized({ request("POST", "/v1/generate", it, body, GENERATE_READ_MS, NDJSON) }) { call ->
            reply.clear()
            outcome = null
            transport { http.stream(call) { line ->
                if (outcome != null || line.isBlank()) return@stream
                val event = json(line)
                val delta = event["delta"] as? JsonPrimitive
                when {
                    delta != null -> {
                        if (!delta.isString) throw failure(AssistantBackendError.FAILED)
                        reply.append(delta.content)
                        if (reply.length > MAX_REPLY_CHARS) throw failure(AssistantBackendError.FAILED)
                        onDelta(delta.content)
                    }
                    (event["done"] as? JsonPrimitive)?.booleanOrNull == true -> outcome = "done"
                    else -> outcome = (event["error"] as? JsonPrimitive)?.contentOrNull ?: "failed"
                }
            } }
        }
        when (outcome) {
            "done" -> {}
            "limit" -> throw failure(AssistantBackendError.LIMIT)
            // "failed", an unknown event, or a stream that ended without a final event
            else -> throw failure(AssistantBackendError.FAILED)
        }
        return reply.toString().ifEmpty { throw failure(AssistantBackendError.FAILED) }
    }

    private fun served(): Set<String> {
        cached?.takeIf { nowMillis() - cachedAt in 0 until MODELS_TTL_MS }?.let { return it }
        val response = authorized({ request("GET", "/v1/models", it, null, SHORT_READ_MS) }, ::send)
        val models = json(response.body)["models"] as? JsonArray ?: throw failure(AssistantBackendError.FAILED)
        val served = models.mapNotNullTo(mutableSetOf()) { entry ->
            val model = entry as? JsonObject ?: return@mapNotNullTo null
            (model["id"] as? JsonPrimitive)?.contentOrNull
                ?.takeIf { (model["available"] as? JsonPrimitive)?.booleanOrNull == true }
        }
        cached = served
        cachedAt = nowMillis()
        return served
    }

    private fun send(request: AssistantHttpRequest) = transport { http.send(request) }

    /** Transport failures become [AssistantBackendError.OFFLINE]; backend errors pass through. */
    private fun <T> transport(block: () -> T): T = try { block() } catch (e: AssistantBackendException) { throw e }
        catch (_: Exception) { throw failure(AssistantBackendError.OFFLINE) }

    /** Runs [send] with a valid install token; a 401 re-installs once, then gives up. */
    private fun authorized(
        make: (String) -> AssistantHttpRequest, send: (AssistantHttpRequest) -> AssistantHttpResponse
    ): AssistantHttpResponse {
        var response = send(make(token()))
        if (response.status == 401) {
            forgetToken()
            response = send(make(install()))
        }
        return checked(response)
    }

    private fun checked(response: AssistantHttpResponse): AssistantHttpResponse = when (response.status) {
        200 -> response
        429 -> throw AssistantBackendException(AssistantBackendError.RATE_LIMITED, response.retryAfterSeconds)
        // 401 twice, 503 busy or not served, other 5xx, and 400/413 (a body this client should never send)
        else -> throw failure(if (response.status >= 500) AssistantBackendError.OFFLINE else AssistantBackendError.UNAVAILABLE)
    }

    private fun token(): String {
        val token = store.assistantSetting(AssistantSettingKey.TOKEN)
        val expires = store.assistantSetting(AssistantSettingKey.TOKEN_EXPIRES)?.toLongOrNull()
        val left = expires?.let { it - nowMillis() / 1000 }
        return if (token != null && left != null && left > REFRESH_BEFORE_S) token else install()
    }

    private fun forgetToken() {
        store.putAssistantSetting(AssistantSettingKey.TOKEN, null)
        store.putAssistantSetting(AssistantSettingKey.TOKEN_EXPIRES, null)
    }

    @OptIn(ExperimentalUuidApi::class)
    private fun installId(): String = store.assistantSetting(AssistantSettingKey.INSTALL_ID)
        ?: Uuid.random().toString().also { store.putAssistantSetting(AssistantSettingKey.INSTALL_ID, it) }

    private fun install(): String {
        val body = buildJsonObject {
            put("installId", installId()); put("platform", config.platform); put("appVersion", config.appVersion)
        }.toString()
        // 401 here means this build's beta key was refused.
        val result = json(checked(send(request("POST", "/v1/install", config.betaKey, body, SHORT_READ_MS))).body)
        val token = (result["token"] as? JsonPrimitive)?.contentOrNull?.takeIf { it.isNotBlank() }
            ?: throw failure(AssistantBackendError.FAILED)
        val expires = (result["expiresAt"] as? JsonPrimitive)?.longOrNull ?: throw failure(AssistantBackendError.FAILED)
        store.putAssistantSetting(AssistantSettingKey.TOKEN, token)
        store.putAssistantSetting(AssistantSettingKey.TOKEN_EXPIRES, expires.toString())
        return token
    }

    private fun request(
        method: String, path: String, bearer: String, body: String?, readTimeoutMs: Int, accept: String = JSON
    ): AssistantHttpRequest {
        val headers = linkedMapOf(
            "Authorization" to "Bearer $bearer",
            "Accept" to accept,
            "Accept-Encoding" to "identity",
            "Cache-Control" to "no-store"
        )
        if (body != null) headers["Content-Type"] = "$JSON; charset=utf-8"
        return AssistantHttpRequest(method, base + path, headers, body, CONNECT_MS, readTimeoutMs)
    }

    private fun json(text: String): JsonObject =
        runCatching { codec.parseToJsonElement(text) as? JsonObject }.getOrNull() ?: throw failure(AssistantBackendError.FAILED)

    private fun failure(error: AssistantBackendError) = AssistantBackendException(error)

    private companion object {
        const val JSON = "application/json"
        const val NDJSON = "application/x-ndjson"
        const val CONNECT_MS = 5_000
        const val SHORT_READ_MS = 10_000
        // The server queues one generation per model for up to 30 s before a reply starts.
        const val GENERATE_READ_MS = 90_000
        const val MODELS_TTL_MS = 5 * 60_000L
        const val REFRESH_BEFORE_S = 86_400L
        const val MAX_REPLY_CHARS = 32_768
    }
}
