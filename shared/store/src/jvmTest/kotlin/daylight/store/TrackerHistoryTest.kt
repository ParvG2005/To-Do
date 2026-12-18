package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.Instant
import kotlinx.serialization.json.*
import kotlin.test.*

/** History questions get the tracker screen's own streak and per-day results, not a few raw entries. */
class TrackerHistoryTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally { driver.close() }
    }

    private fun Rig.history(request: String): JsonArray? =
        Json.parseToJsonElement(store.assistantContext(request)).jsonObject["observations"]?.jsonObject?.get("trackerHistory")?.jsonArray

    private fun day(date: String) = Instant.parse("${date}T04:30:00Z") // 10:00 in Kolkata

    @Test fun historyQuestionsGetStreaksAndDays() = scenario {
        now = day("2026-12-08")
        val gym = run(SaveTracker(Tracker(name = "Gym", fields = listOf(TrackField("done", "Done", "yesNo")), goal = TrackGoal("day", 1.0))))
        // Logged 8-11 and 13-15; the 12th is missed; the 14th is also excused.
        for (d in listOf("08", "09", "10", "11", "13", "14", "15")) {
            now = day("2026-12-$d"); run(LogEntry(gym, listOf(TrackValue("done", "true"))))
        }
        run(ExcuseDays("2026-12-14", "2026-12-14", gym, "travel"))
        now = day("2026-12-15")

        val h = history("which days did I miss gym")!!.single().jsonObject
        assertEquals(gym, h.getValue("trackerId").jsonPrimitive.content)
        assertEquals(2, h.getValue("streak").jsonPrimitive.int) // An excused day neither breaks nor extends a streak.
        assertEquals(4, h.getValue("best").jsonPrimitive.int)
        assertEquals(1, h.getValue("missedPeriods").jsonPrimitive.int)
        val days = h.getValue("days").jsonObject
        assertEquals("2026-12-08", days.getValue("from").jsonPrimitive.content)
        assertEquals(listOf("2026-12-12"), days.getValue("missed").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(listOf("2026-12-14"), days.getValue("excused").jsonArray.map { it.jsonPrimitive.content })
        assertEquals(7, days.getValue("met").jsonArray.size)

        assertNotNull(history("gym streak kitne din ka hai"))
        for (request in listOf("how long have I kept up gym", "what's my best stretch at gym", "longest run of gym days?",
            "how often do I actually go to the gym", "did I fall off with gym", "am I more consistent at gym now",
            "gym kitne din se kar raha hu", "gym mein regular ho raha hu kya", "gym pehle se better hai kya"))
            assertEquals(gym, history(request)?.single()?.jsonObject?.getValue("trackerId")?.jsonPrimitive?.content, request)
        // Logging is not a history question.
        assertNull(history("log gym"))
    }

    @Test fun privateTrackersGetNoHistory() = scenario {
        unlock(true); run(SaveTracker(Tracker(name = "Therapy", fields = listOf(TrackField("done", "Done", "yesNo")), goal = TrackGoal("week", 1.0), isPrivate = true)))
        unlock(false)
        assertNull(history("what's my therapy streak"))
    }
}
