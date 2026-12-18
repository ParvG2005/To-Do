package daylight.store

import java.net.HttpURLConnection
import java.net.URI

actual fun platformAssistantHttp(): AssistantHttp = UrlConnectionAssistantHttp()

/** HttpURLConnection transport: no redirects, no caches, explicit timeouts. Cleartext URLs also need the app's
 * network security config to allow the host. */
internal class UrlConnectionAssistantHttp : AssistantHttp {
    override fun send(request: AssistantHttpRequest): AssistantHttpResponse = exchange(request, null)

    override fun stream(request: AssistantHttpRequest, onLine: (String) -> Unit): AssistantHttpResponse =
        exchange(request, onLine)

    private fun exchange(request: AssistantHttpRequest, onLine: ((String) -> Unit)?): AssistantHttpResponse {
        val connection = try { URI(request.url).toURL().openConnection() as HttpURLConnection }
            catch (_: Exception) { throw AssistantHttpException("Bad assistant URL") }
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = request.connectTimeoutMs
            connection.readTimeout = request.readTimeoutMs
            connection.requestMethod = request.method
            request.headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
            val body = request.body?.encodeToByteArray()
            if (body != null) {
                connection.doOutput = true
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            }
            val status = connection.responseCode
            val retryAfter = connection.getHeaderField("Retry-After")?.trim()?.toIntOrNull() ?: -1
            if (status == HttpURLConnection.HTTP_OK && onLine != null) {
                connection.inputStream.bufferedReader(Charsets.UTF_8).use { reader ->
                    while (true) onLine(reader.readLine() ?: break)
                }
                return AssistantHttpResponse(status, "", retryAfter)
            }
            val stream = if (status >= 400) connection.errorStream else connection.inputStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            return AssistantHttpResponse(status, text, retryAfter)
        } catch (e: java.io.IOException) {
            throw AssistantHttpException(e.javaClass.simpleName)
        } finally {
            connection.disconnect()
        }
    }
}
