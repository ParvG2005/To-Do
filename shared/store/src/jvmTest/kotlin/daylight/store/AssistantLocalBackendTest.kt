package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.encodeToString
import kotlin.test.*

/** Variant B: a model on the device needs no server consent, and a failure falls back without saying "Offline". */
class AssistantLocalBackendTest {
    private class Local(var fail: Boolean = false) : AssistantBackend {
        override val local = true
        val prompts = mutableListOf<String>()
        override fun available(tier: AssistantTier) = tier == AssistantTier.FLASH
        override fun count(tier: AssistantTier, prompt: String) = prompt.length / 4
        override fun generate(tier: AssistantTier, prompt: String, grammar: String, onDelta: (String) -> Unit): String {
            if (fail) throw AssistantBackendException(AssistantBackendError.FAILED)
            prompts += prompt
            onDelta(REPLY)
            return REPLY
        }
    }

    private fun rig(test: (DaylightStore) -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            test(Rig(DaylightDatabase(driver)).store)
        } finally { driver.close() }
    }

    @Test fun localModelAnswersWithoutServerConsent() = rig { store ->
        assertFalse(store.assistantServerConsent)
        val backend = Local()
        val client = AssistantClient(store, backend)
        val models = client.models()
        assertTrue(models.reachable)
        assertEquals(listOf(AssistantTier.FLASH), models.available)
        val result = client.ask(REQUEST, AssistantTier.FLASH) {}
        assertEquals(AssistantClient.LOCAL, result.source)
        assertNull(result.notice)
        assertEquals("propose", codec.decodeFromString<AssistantPreview>(result.preview).outcome)
        assertEquals(1, backend.prompts.size)
    }

    @Test fun localFailureFallsBackWithoutClaimingOffline() = rig { store ->
        val result = AssistantClient(store, Local(fail = true)).ask(REQUEST, AssistantTier.FLASH) {}
        assertEquals(AssistantClient.DEVICE, result.source)
        assertEquals(AssistantClient.MODEL_UNAVAILABLE, result.notice)
    }

    private companion object {
        const val REQUEST = "Add a task to buy milk"
        val REPLY = codec.encodeToString(AssistantAnswer("propose", listOf(CreateTask("Buy milk").assistantCall()), false, ""))
    }
}
