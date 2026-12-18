package daylight.store

/** One HTTP exchange for [AssistantHttp]. [body] is UTF-8 JSON or null for a GET. */
class AssistantHttpRequest(
    val method: String,
    val url: String,
    val headers: Map<String, String>,
    val body: String?,
    val connectTimeoutMs: Int,
    val readTimeoutMs: Int
)

/** [status] is the HTTP status. [body] is the whole body, or empty when a 200 stream was handed to the line
 * reader. [retryAfterSeconds] is the Retry-After header in seconds, or -1 when absent. */
class AssistantHttpResponse(val status: Int, val body: String, val retryAfterSeconds: Int = -1)

/** The network could not be reached or the exchange broke off. Never carries request or reply text. */
class AssistantHttpException(message: String) : Exception(message)

/** Blocking platform transport. Call it off the main thread. No redirects are followed and nothing is cached.
 * Transport failures (no route, refused, timeout, broken stream) throw; HTTP error statuses are returned. */
interface AssistantHttp {
    fun send(request: AssistantHttpRequest): AssistantHttpResponse

    /** Like [send], but a 200 body is read as UTF-8 lines handed to [onLine] as they arrive; the returned body
     * is then empty. Any other status returns its body unread by [onLine]. */
    fun stream(request: AssistantHttpRequest, onLine: (String) -> Unit): AssistantHttpResponse
}

/** The platform's transport: HttpURLConnection on Android and the JVM, NSURLSession on iOS. */
expect fun platformAssistantHttp(): AssistantHttp
