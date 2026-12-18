package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.json.*
import kotlin.test.*

/** Everyday ways of moving one day of a repeating task show that day's occurrence to the model. */
class OccurrenceWordingTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test() // 10:00 on Tuesday 15 December 2026, Kolkata
        } finally { driver.close() }
    }

    private fun Rig.occurrences(request: String): List<String> =
        Json.parseToJsonElement(store.assistantContext(request)).jsonObject.getValue("context").jsonObject["occurrences"]
            ?.jsonArray?.map { it.jsonObject.getValue("id").jsonPrimitive.content }.orEmpty()

    @Test fun moveWordsShowTheOccurrence() = scenario {
        val yoga = run(CreateTask("Yoga", repeatRule = RepeatRule("daily", "2026-12-01")))
        for (request in listOf(
            "move Yoga on Saturday to Sunday",
            "push yoga on saturday to sunday morning",
            "shift Yoga this saturday to sunday",
            "Yoga saturday wala aage badha do sunday ko",
            "delay saturday's yoga by a day",
        )) assertTrue(occurrences(request).any { it.startsWith(yoga) && it.endsWith("@2026-12-19") }, request)
        // "sun na" is Hinglish for "listen", not Sunday.
        assertTrue(occurrences("sun na, mark Yoga done for saturday").none { it.endsWith("@2026-12-20") })
        // A plain rename still carries no occurrences.
        assertEquals(emptyList(), occurrences("rename Yoga to Morning yoga"))
    }
}
