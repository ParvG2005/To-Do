package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import java.net.InetSocketAddress
import java.net.ServerSocket
import kotlin.test.*

/** The real HttpURLConnection transport against a tiny in-process server, NDJSON streaming included. */
class AssistantHttpTransportTest {
    private fun HttpExchange.reply(status: Int, body: String, type: String = "application/json") {
        val bytes = body.encodeToByteArray()
        responseHeaders.add("Content-Type", type)
        sendResponseHeaders(status, if (bytes.isEmpty()) -1 else bytes.size.toLong())
        if (bytes.isNotEmpty()) responseBody.use { it.write(bytes) } else close()
    }

    private fun withServer(test: (base: String, seen: MutableList<String>) -> Unit) {
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            val auth = exchange.requestHeaders.getFirst("Authorization").orEmpty()
            val body = exchange.requestBody.readBytes().decodeToString()
            seen += "${exchange.requestMethod} $path"
            when {
                path == "/v1/install" && auth == "Bearer beta" ->
                    exchange.reply(200, """{"token":"live","expiresAt":${Long.MAX_VALUE / 2000}}""")
                auth != "Bearer live" -> exchange.reply(401, """{"error":"unauthorized"}""")
                path == "/v1/models" -> exchange.reply(200, """{"models":[{"id":"flash","available":true},{"id":"think","available":false}]}""")
                path == "/v1/count" -> exchange.reply(200, """{"count":${200 + body.length / 100}}""")
                path == "/v1/generate" -> {
                    exchange.responseHeaders.add("Content-Type", "application/x-ndjson")
                    exchange.sendResponseHeaders(200, 0) // chunked
                    exchange.responseBody.use { out ->
                        for (piece in REPLY.chunked(5)) {
                            out.write((buildJsonObject { put("delta", piece) }.toString() + "\n").encodeToByteArray())
                            out.flush()
                        }
                        out.write("{\"done\":true}\n".encodeToByteArray())
                    }
                }
                path == "/busy" -> { exchange.responseHeaders.add("Retry-After", "17"); exchange.reply(429, """{"error":"rate"}""") }
                path == "/moved" -> { exchange.responseHeaders.add("Location", "/v1/models"); exchange.reply(302, "") }
                else -> exchange.reply(404, "{}")
            }
        }
        server.start()
        try { test("http://127.0.0.1:${server.address.port}", seen) } finally { server.stop(0) }
    }

    @Test fun clientWorksEndToEndOverRealHttp() = withServer { base, seen ->
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            val rig = Rig(DaylightDatabase(driver))
            rig.store.assistantServerConsent = true
            val client = rig.store.assistantClient(AssistantServerConfig(base, "beta", "jvm", "test"))
            val deltas = mutableListOf<String>()
            val result = client.ask("Add a task to buy milk", AssistantTier.FLASH) { deltas += it }
            assertEquals("server", result.source, result.preview)
            assertEquals("propose", codec.decodeFromString<AssistantPreview>(result.preview).outcome, result.preview)
            assertEquals(REPLY, deltas.joinToString(""))
            assertTrue(deltas.size > 1, "the reply arrived in pieces")
            assertEquals(listOf("POST /v1/install", "GET /v1/models", "POST /v1/count", "POST /v1/generate"), seen.toList())
            assertFalse(client.models().isAvailable(AssistantTier.THINK))
        } finally { driver.close() }
    }

    @Test fun transportReportsStatusRetryAfterAndRefusesRedirects() = withServer { base, _ ->
        val http = platformAssistantHttp()
        fun get(path: String) = http.send(AssistantHttpRequest("GET", base + path, mapOf("Authorization" to "Bearer live"), null, 2_000, 2_000))
        val busy = get("/busy")
        assertEquals(429, busy.status)
        assertEquals(17, busy.retryAfterSeconds)
        assertEquals(302, get("/moved").status)
        assertEquals(-1, get("/v1/models").retryAfterSeconds)
        val lines = mutableListOf<String>()
        val streamed = http.stream(AssistantHttpRequest("POST", "$base/v1/generate", mapOf("Authorization" to "Bearer live"),
            "{}", 2_000, 2_000)) { lines += it }
        assertEquals(200, streamed.status)
        assertEquals("", streamed.body)
        assertEquals("""{"done":true}""", lines.last())
        val refused = http.stream(AssistantHttpRequest("POST", "$base/v1/generate", emptyMap(), "{}", 2_000, 2_000)) { fail("no lines") }
        assertEquals(401, refused.status)
    }

    @Test fun unreachableServerThrowsTransportError() {
        val port = ServerSocket(0).use { it.localPort }
        assertFailsWith<AssistantHttpException> {
            platformAssistantHttp().send(AssistantHttpRequest("GET", "http://127.0.0.1:$port/v1/models", emptyMap(), null, 1_000, 1_000))
        }
    }

    private companion object {
        val REPLY = codec.encodeToString(AssistantAnswer("propose", listOf(CreateTask("Buy milk").assistantCall()), false, ""))
    }
}
