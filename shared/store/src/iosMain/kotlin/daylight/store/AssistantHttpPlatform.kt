package daylight.store

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.*
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.NSEC_PER_MSEC
import platform.darwin.NSObject
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time

actual fun platformAssistantHttp(): AssistantHttp = SessionAssistantHttp()

/** Refuses every redirect: the request goes to the configured host or nowhere. */
private class NoRedirects : NSObject(), NSURLSessionTaskDelegateProtocol {
    override fun URLSession(
        session: NSURLSession, task: NSURLSessionTask, willPerformHTTPRedirection: NSHTTPURLResponse,
        newRequest: NSURLRequest, completionHandler: (NSURLRequest?) -> Unit
    ) = completionHandler(null)
}

/** NSURLSession transport. Blocks the calling (background) thread on a semaphore until the task finishes.
 * Streaming reads the whole body, then hands it over line by line. Ephemeral: no cache, cookies or credentials
 * are stored. Plain-http hosts also need the app's App Transport Security settings to allow them. */
@OptIn(ExperimentalForeignApi::class, BetaInteropApi::class)
internal class SessionAssistantHttp : AssistantHttp {
    private class Outcome(var status: Int = 0, var body: String = "", var retryAfter: Int = -1, var failed: Boolean = true)

    override fun send(request: AssistantHttpRequest): AssistantHttpResponse = exchange(request)

    override fun stream(request: AssistantHttpRequest, onLine: (String) -> Unit): AssistantHttpResponse {
        val response = exchange(request)
        if (response.status != 200) return response
        response.body.split('\n').forEach { onLine(it.removeSuffix("\r")) }
        return AssistantHttpResponse(response.status, "", response.retryAfterSeconds)
    }

    private fun exchange(request: AssistantHttpRequest): AssistantHttpResponse {
        val url = NSURL.URLWithString(request.url) ?: throw AssistantHttpException("Bad assistant URL")
        val readSeconds = request.readTimeoutMs / 1000.0
        val configuration = NSURLSessionConfiguration.ephemeralSessionConfiguration.apply {
            setURLCache(null)
            setRequestCachePolicy(NSURLRequestReloadIgnoringLocalCacheData)
            setTimeoutIntervalForRequest(readSeconds)
            setTimeoutIntervalForResource((request.connectTimeoutMs + request.readTimeoutMs) / 1000.0 + 30.0)
            setHTTPShouldSetCookies(false)
        }
        val session = NSURLSession.sessionWithConfiguration(configuration, NoRedirects(), null)
        val call = NSMutableURLRequest.requestWithURL(url, NSURLRequestReloadIgnoringLocalCacheData, readSeconds)
        call.setHTTPMethod(request.method)
        request.headers.forEach { (name, value) -> call.setValue(value, forHTTPHeaderField = name) }
        request.body?.let { call.setHTTPBody(NSString.create(string = it).dataUsingEncoding(NSUTF8StringEncoding)) }

        val outcome = Outcome()
        val done = dispatch_semaphore_create(0)
        val task = session.dataTaskWithRequest(call) { data, response, error ->
            val http = response as? NSHTTPURLResponse
            if (error == null && http != null) {
                outcome.status = http.statusCode.toInt()
                outcome.retryAfter = http.valueForHTTPHeaderField("Retry-After")?.trim()?.toIntOrNull() ?: -1
                outcome.body = data?.let { NSString.create(data = it, encoding = NSUTF8StringEncoding)?.toString() }.orEmpty()
                outcome.failed = false
            }
            dispatch_semaphore_signal(done)
        }
        task.resume()
        val limitMs = request.connectTimeoutMs.toLong() + request.readTimeoutMs + 60_000L
        val timedOut = dispatch_semaphore_wait(done, dispatch_time(DISPATCH_TIME_NOW, limitMs * NSEC_PER_MSEC.toLong())) != 0L
        if (timedOut) task.cancel()
        session.finishTasksAndInvalidate()
        if (timedOut || outcome.failed) throw AssistantHttpException("Assistant request failed")
        return AssistantHttpResponse(outcome.status, outcome.body, outcome.retryAfter)
    }
}
