package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes

/** The shared assistant client against a scripted server: tokens, availability, counting, streaming, fallbacks. */
class AssistantClientTest {
    private class Reply(val status: Int, val body: String = "", val lines: List<String> = emptyList(), val retryAfter: Int = -1)

    /** Records every request; [route] decides the reply. [offline] makes every exchange fail in transport. */
    private class FakeHttp(var route: (AssistantHttpRequest) -> Reply) : AssistantHttp {
        val calls = mutableListOf<AssistantHttpRequest>()
        var offline = false
        val paths get() = calls.map { it.url.removePrefix(BASE) }

        private fun exchange(request: AssistantHttpRequest): Reply {
            calls += request
            if (offline) throw AssistantHttpException("offline")
            return route(request)
        }
        override fun send(request: AssistantHttpRequest): AssistantHttpResponse =
            exchange(request).let { AssistantHttpResponse(it.status, it.body, it.retryAfter) }
        override fun stream(request: AssistantHttpRequest, onLine: (String) -> Unit): AssistantHttpResponse {
            val reply = exchange(request)
            if (reply.status != 200) return AssistantHttpResponse(reply.status, reply.body, reply.retryAfter)
            reply.lines.forEach(onLine)
            return AssistantHttpResponse(200, "", reply.retryAfter)
        }
    }

    private inner class Server(val rig: Rig) {
        var installs = 0
        var thinkAvailable = false
        var countValue = 300
        var count: (AssistantHttpRequest) -> Reply = { Reply(200, """{"count":$countValue}""") }
        var generate: (AssistantHttpRequest) -> Reply = { Reply(200, lines = stream(REPLY)) }
        var models: (AssistantHttpRequest) -> Reply = {
            Reply(200, """{"models":[{"id":"flash","label":"Flash","window":1024,"requestLimit":300,"responseTokens":192,"available":true},
                {"id":"think","label":"Think","window":4096,"requestLimit":1000,"responseTokens":768,"available":$thinkAvailable}]}""")
        }
        val http = FakeHttp { request ->
            when (request.url.removePrefix(BASE)) {
                "/v1/install" -> {
                    installs++
                    Reply(200, """{"token":"tok-$installs","expiresAt":${rig.now.epochSeconds + 7 * 86_400}}""")
                }
                "/v1/models" -> models(request)
                "/v1/count" -> count(request)
                "/v1/generate" -> generate(request)
                else -> Reply(404)
            }
        }
        val client = AssistantClient(rig.store, CONFIG, http)
    }

    private fun scenario(test: Server.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            val rig = Rig(DaylightDatabase(driver))
            rig.store.assistantServerConsent = true
            Server(rig).test()
        } finally { driver.close() }
    }

    private fun String.preview() = codec.decodeFromString<AssistantPreview>(this)
    private fun AssistantHttpRequest.json() = codec.parseToJsonElement(requireNotNull(body)).jsonObject
    private fun AssistantHttpRequest.field(name: String) = json().getValue(name).jsonPrimitive.content

    @Test fun happyPathCountsStreamsAndStagesTheProposal() = scenario {
        val messages = store().assistantModelMessages(REQUEST, 192) { 300 }
        val deltas = StringBuilder()
        val result = client.ask(REQUEST, AssistantTier.FLASH) { deltas.append(it) }
        assertEquals("server", result.source)
        assertNull(result.notice)
        val preview = result.preview.preview()
        assertEquals("propose", preview.outcome, result.preview)
        assertEquals(1, preview.cards.size)
        assertEquals(REPLY, deltas.toString())
        assertEquals(listOf("/v1/install", "/v1/models", "/v1/count", "/v1/generate"), http.paths)

        val install = http.calls[0]
        assertEquals("Bearer beta-key", install.headers["Authorization"])
        assertEquals("jvm", install.field("platform"))
        assertEquals("test", install.field("appVersion"))
        assertTrue(Regex("[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}").matches(install.field("installId")))
        assertTrue(http.calls.drop(1).all { it.headers["Authorization"] == "Bearer tok-1" })

        val count = http.calls[2]
        val generate = http.calls[3]
        assertEquals("flash", count.field("model"))
        assertEquals("flash", generate.field("model"))
        // The prompt generated is exactly the prompt counted, rendered from the store's messages.
        assertEquals(count.field("prompt"), generate.field("prompt"))
        assertEquals(AssistantClient.render(messages), generate.field("prompt"))
        assertEquals(store().assistantModelGrammar(messages, "gbnf"), generate.field("grammar"))
        assertEquals("application/x-ndjson", generate.headers["Accept"])
        assertEquals(AssistantModel.SMALL, store().assistantModel)

        // The proposal is real: applying it creates the task.
        assertTrue(store().assistantApply(result.preview).contains("\"ok\":true"))
    }

    @Test fun promptRenderingIsExactQwenChatMl() {
        val messages = """[{"role":"system","content":"Rules\nline"},{"role":"user","content":"{\"request\":\"hi\"}"}]"""
        assertEquals(
            "<|im_start|>system\nRules\nline<|im_end|>\n" +
                "<|im_start|>user\n{\"request\":\"hi\"}<|im_end|>\n" +
                "<|im_start|>assistant\n<think>\n\n</think>\n\n",
            AssistantClient.render(messages))
    }

    @Test fun offlineFallsBackToTheDeviceParser() = scenario {
        http.offline = true
        val result = client.ask(REQUEST, AssistantTier.FLASH) {}
        assertEquals("device", result.source)
        assertEquals("Offline · handled on this device", result.notice)
        assertEquals(store().assistantPreview(REQUEST).preview().outcome, result.preview.preview().outcome)
        assertFalse(client.models().reachable)
    }

    @Test fun serverErrorsAndFailedGenerationsFallBack() = scenario {
        generate = { Reply(503) }
        assertEquals("device", client.ask(REQUEST, AssistantTier.FLASH) {}.source)
        generate = { Reply(200, lines = listOf("""{"delta":"{\"out"}""", """{"error":"failed"}""")) }
        assertEquals("Offline · handled on this device", client.ask(REQUEST, AssistantTier.FLASH) {}.notice)
        generate = { Reply(200, lines = listOf("""{"delta":"{\"out"}""")) } // the stream ended early
        assertEquals("device", client.ask(REQUEST, AssistantTier.FLASH) {}.source)
        count = { Reply(500) }
        assertEquals("device", client.ask(REQUEST, AssistantTier.FLASH) {}.source)
    }

    @Test fun unauthorizedReinstallsOnceThenGivesUp() = scenario {
        var rejected = 0
        models = { request ->
            if (request.headers["Authorization"] == "Bearer tok-1") { rejected++; Reply(401) }
            else Reply(200, """{"models":[{"id":"flash","available":true}]}""")
        }
        assertEquals("server", client.ask(REQUEST, AssistantTier.FLASH) {}.source)
        assertEquals(1, rejected)
        assertEquals(2, installs)
        assertTrue(http.calls.filter { it.url.endsWith("/v1/generate") }.all { it.headers["Authorization"] == "Bearer tok-2" })

        // A token the server keeps refusing: one re-install, then the device answers.
        http.calls.clear()
        installs = 0
        rig.now += 6.minutes // past the availability cache
        models = { Reply(401) }
        val result = client.ask(REQUEST, AssistantTier.FLASH) {}
        assertEquals("device", result.source)
        assertEquals(listOf("/v1/models", "/v1/install", "/v1/models"), http.paths)
        assertEquals(1, installs)
    }

    @Test fun rateLimitTellsThePersonInsteadOfFallingBack() = scenario {
        count = { Reply(429, retryAfter = 30) }
        val result = client.ask(REQUEST, AssistantTier.FLASH) {}
        val preview = result.preview.preview()
        assertEquals("clarify", preview.outcome)
        assertEquals("Too many requests. Try again in a minute.", preview.message)
        assertNull(result.notice)
        assertTrue(http.paths.none { it == "/v1/generate" })
    }

    @Test fun limitAndOversizedPromptsGetTheModelsTooLongMessage() = scenario {
        generate = { Reply(200, lines = listOf("""{"delta":"{"}""", """{"error":"limit"}""")) }
        val reply = client.ask(REQUEST, AssistantTier.FLASH) {}.preview.preview()
        assertEquals("clarify", reply.outcome)
        assertEquals(AssistantModel.SMALL.tooLong, reply.message)

        http.calls.clear()
        countValue = 5_000 // never fits the 1,024 window
        val tooBig = client.ask(REQUEST, AssistantTier.FLASH) {}.preview.preview()
        assertEquals(AssistantModel.SMALL.tooLong, tooBig.message)
        // A whole list that doesn't fit is about the list, not the length of the message.
        assertTrue("That list has more tasks" in client.ask("Move all of Groceries to Friday").preview.preview().message)
        assertTrue(http.paths.none { it == "/v1/generate" })

        // A request over the character limit never reaches the server at all.
        http.calls.clear()
        val long = client.ask("a".repeat(301), AssistantTier.FLASH) {}.preview.preview()
        assertEquals(AssistantModel.SMALL.tooLong, long.message)
        assertTrue(http.paths.none { it == "/v1/count" || it == "/v1/generate" })
    }

    @Test fun countsAreCachedWithinAnAsk() = scenario {
        countValue = 5_000
        client.ask(REQUEST, AssistantTier.FLASH) {}
        val prompts = http.calls.filter { it.url.endsWith("/v1/count") }.map { it.field("prompt") }
        assertTrue(prompts.isNotEmpty())
        // The fitter retries trimmed prompts; an empty library renders the same prompt at every level but the last,
        // which leaves out empty sections.
        assertEquals(prompts.distinct(), prompts)
        assertEquals(2, prompts.size)
    }

    @Test fun thinkUnavailableNeverSilentlyUsesAnotherModel() = scenario {
        val result = client.ask(REQUEST, AssistantTier.THINK) {}
        val preview = result.preview.preview()
        assertEquals("clarify", preview.outcome)
        assertEquals("Think is coming soon. Switch to Flash to keep going.", preview.message)
        assertTrue(http.paths.none { it == "/v1/count" || it == "/v1/generate" })
        assertEquals(AssistantModel.LARGE, store().assistantModel)

        val availability = client.models()
        assertTrue(availability.reachable)
        assertTrue(availability.isAvailable(AssistantTier.FLASH))
        assertFalse(availability.isAvailable(AssistantTier.THINK))
        assertEquals(1, http.paths.count { it == "/v1/models" }, "availability is cached")

        rig.now += 6.minutes
        thinkAvailable = true
        assertTrue(client.models().isAvailable(AssistantTier.THINK))
        val think = client.ask(REQUEST, AssistantTier.THINK) {}
        assertEquals("server", think.source)
        assertEquals("think", http.calls.last().field("model"))
    }

    @Test fun withoutConsentNothingIsSent() = scenario {
        store().assistantServerConsent = false
        val result = client.ask(REQUEST, AssistantTier.FLASH) {}
        assertEquals("device", result.source)
        assertNull(result.notice)
        assertFalse(client.models().reachable)
        assertTrue(http.calls.isEmpty())
    }

    @Test fun tokenIsKeptAndRenewedInItsLastDay() = scenario {
        client.ask(REQUEST, AssistantTier.FLASH) {}
        assertEquals(1, installs)
        // A new client (next launch) reuses the stored token.
        val next = AssistantClient(store(), CONFIG, http)
        rig.now += 120.hours
        next.ask(REQUEST, AssistantTier.FLASH) {}
        assertEquals(1, installs)
        val id = http.calls.first().field("installId")
        // Less than a day left: renew before using it, with the same install id.
        rig.now += 36.hours
        http.calls.clear()
        next.ask(REQUEST, AssistantTier.FLASH) {}
        assertEquals(2, installs)
        assertEquals("/v1/install", http.paths.first())
        assertEquals(id, http.calls.first().field("installId"))
        assertTrue(http.calls.drop(1).all { it.headers["Authorization"] == "Bearer tok-2" })
    }

    @Test fun settingsPersistAcrossRestarts() = scenario {
        assertEquals(AssistantTier.FLASH, store().assistantTier)
        assertFalse(store().assistantServerNoticeShown)
        store().assistantTier = AssistantTier.THINK
        store().assistantServerNoticeShown = true
        assertEquals(AssistantModel.LARGE, store().assistantModel)
        rig.restart()
        assertEquals(AssistantTier.THINK, store().assistantTier)
        assertTrue(store().assistantServerConsent)
        assertTrue(store().assistantServerNoticeShown)
    }

    @Test fun upgradeFromFiveAddsAssistantSettingsAndKeepsData() {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            driver.execute(null, "CREATE TABLE entity (key TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)", 0)
            DaylightDatabase.Schema.migrate(driver, 1, 5)
            val db = DaylightDatabase(driver)
            db.notificationsQueries.store("alerts", "prior")
            DaylightDatabase.Schema.migrate(driver, 5, DaylightDatabase.Schema.version)
            assertEquals("prior", db.notificationsQueries.load("alerts").executeAsOne())
            db.assistantServerQueries.putSetting("tier", "think")
            assertEquals("think", db.assistantServerQueries.setting("tier").executeAsOne())
        } finally { driver.close() }
    }

    private fun Server.store() = rig.store

    private companion object {
        const val BASE = "http://assistant.test"
        val CONFIG = AssistantServerConfig("$BASE/", "beta-key", "jvm", "test")
        const val REQUEST = "Add a task to buy milk"
        val REPLY = codec.encodeToString(AssistantAnswer("propose", listOf(CreateTask("Buy milk").assistantCall()), false, ""))
        fun stream(reply: String) = reply.chunked(7).map { buildJsonObject { put("delta", it) }.toString() } + """{"done":true}"""
    }
}
