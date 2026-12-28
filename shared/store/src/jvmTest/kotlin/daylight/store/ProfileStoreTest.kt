package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.serialization.json.*
import kotlin.io.encoding.Base64
import kotlin.test.*

/** The name, the one question about it, and the first steps. Tuesday 15 December 2026, 10:00. */
class ProfileStoreTest {
    private fun scenario(test: Rig.() -> Unit) {
        val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        try {
            DaylightDatabase.Schema.create(driver)
            Rig(DaylightDatabase(driver)).test()
        } finally { driver.close() }
    }

    private fun json(text: String) = codec.parseToJsonElement(text).jsonObject
    private fun JsonObject.text(key: String) = getValue(key).jsonPrimitive.contentOrNull
    private fun JsonObject.flag(key: String) = getValue(key).jsonPrimitive.boolean
    private fun Rig.profile() = json(store.profile())
    private fun Rig.save(name: String, more: String = "") = json(store.saveProfile("""{"name":${JsonPrimitive(name)}$more}"""))
    private fun Rig.steps() = codec.parseToJsonElement(store.firstSteps()).jsonArray.map { it.jsonObject }
    private fun Rig.open() = steps().filter { !it.flag("done") && !it.flag("dismissed") }.map { it.text("id") }

    @Test fun theNameIsAskedOnce() = scenario {
        run(CreateTask("From before the update"))
        assertFalse(profile().flag("asked"))
        assertNull(profile().text("name"))
        assertNull(profile().text("greetingName"), "no name reads as the neutral greeting")
        assertTrue(json(store.skipName()).flag("ok"))
        restart()
        assertTrue(profile().flag("asked"))
        assertNull(profile().text("name"))
        assertTrue(save("Aanya").flag("ok"))
        assertTrue(json(store.removeProfile()).flag("ok"))
        restart()
        assertTrue(profile().flag("asked"), "removing the name does not bring the question back")
        assertNull(profile().text("name"))
        assertEquals(listOf("From before the update"), snapshot().tasks.map { it.title })
    }

    @Test fun anUpdatedLibraryIsAskedToo() {
        for (version in 5L..DaylightDatabase.Schema.version) {
            val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
            try {
                driver.execute(null, "CREATE TABLE entity (key TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)", 0)
                DaylightDatabase.Schema.migrate(driver, 1, version)
                driver.execute(null, """INSERT INTO entity VALUES ('settings', '{"appearance":"dark"}')""", 0)
                DaylightDatabase.Schema.migrate(driver, version, DaylightDatabase.Schema.version)
                with(Rig(DaylightDatabase(driver))) {
                    assertFalse(profile().flag("asked"), "version $version")
                    assertTrue(save("Aanya").flag("ok"))
                    assertEquals("Aanya", profile().text("name"))
                    assertEquals("""{"ok":true,"id":null,"error":null,"goals":[]}""", store.goals(null))
                    assertEquals("dark", snapshot().settings.appearance)
                }
            } finally { driver.close() }
        }
    }

    @Test fun anyNameCanBeSavedHiddenAndEdited() = scenario {
        for (name in listOf("Aanya", "आन्या शर्मा", "王", "محمد", "O’Neil", "🦄")) {
            assertTrue(save("  $name \n").flag("ok"))
            assertEquals(name, profile().text("name"))
        }
        assertTrue(save("Aanya \t  Sharma", ""","showName":false""").flag("ok"))
        profile().let {
            assertEquals("Aanya Sharma", it.text("name"), "Edit profile still shows it")
            assertFalse(it.flag("showName"))
            assertNull(it.text("greetingName"))
            assertNull(it.text("initials"))
        }
        save("Aanya S")
        assertFalse(profile().flag("showName"), "a new name does not show a hidden one")
        save("Aanya S", ""","showName":true""")
        assertEquals("Aanya S" to "AS", profile().let { it.text("greetingName") to it.text("initials") })
        for (blank in listOf("", "  \n", "\u200B\u200D")) assertEquals("Enter a name, or choose Not now.", save(blank).text("error"))
        assertEquals("Use a name of up to 60 characters.", save("a".repeat(61)).text("error"))
        assertTrue(save("🦄".repeat(60)).flag("ok"))
    }

    @Test fun theNameIsNeverPartOfUndoOrTheLibrary() = scenario {
        run(CreateTask("Essay"))
        val rows = store.readRows()
        val change = store.lastChange()
        save("ZEBRANAME")
        assertEquals(change, store.lastChange())
        assertEquals(rows, store.readRows())
        assertFalse("ZEBRANAME" in store.snapshot())
        run(Undo)
        assertEquals("ZEBRANAME", profile().text("name"))
    }

    @Test fun aBackupHoldsTheNameOnlyWhenAsked() = scenario {
        run(CreateTask("Essay"))
        save("ZEBRANAME", ""","showName":false""")
        val without = backupResult(store.exportBackup(false, "1.4"))
        val with = backupResult(store.exportBackup(false, true, "1.4"))
        fun text(r: BackupResult) = DaylightZip.read(Base64.decode(r.data!!)).values.joinToString { it.decodeToString() }
        assertFalse("ZEBRANAME" in text(without))
        assertTrue("ZEBRANAME" in text(with))
        assertNull(without.includesProfile)
        assertEquals(true, with.includesProfile)
        assertEquals(true, backupResult(store.inspectBackup(with.data!!)).includesProfile)

        // A backup without a name leaves the one on this phone alone.
        save("Local")
        backupResult(store.restoreBackup(without.data!!, true))
        assertEquals("Local", profile().text("name"))
        backupResult(store.restoreBackup(with.data!!, true))
        assertEquals("ZEBRANAME", profile().text("name"))
        assertFalse(profile().flag("showName"))
        store.removeProfile()
        assertNull(backupResult(store.exportBackup(false, true, "1.4")).includesProfile, "nothing to include")
    }

    @Test fun aRestoredNameAnswersTheQuestion() = scenario {
        save("Aanya")
        val file = backupResult(store.exportBackup(false, true, "1.4")).data!!
        scenario {
            backupResult(store.restoreBackup(file, true))
            assertTrue(profile().flag("asked"))
            assertEquals("Aanya", profile().text("name"))
        }
        val files = DaylightZip.read(Base64.decode(file))
        val broken = Base64.encode(DaylightZip.write(files + ("profile.json" to """{"name":"  "}""".encodeToByteArray())))
        backupResult(store.restoreBackup(broken, true), false)
        assertEquals("Aanya", profile().text("name"))
    }

    @Test fun firstStepsFollowWhatExists() = scenario {
        assertEquals(listOf<String?>("template", "task", "block", "tracker", "goal"), open())
        assertTrue(json(store.dismissFirstStep("tracker")).flag("ok"))
        assertEquals("That step isn’t here.", json(store.dismissFirstStep("homework")).text("error"))
        run(CreateTask("Essay"))
        assertEquals(listOf<String?>("template", "block", "goal"), open())
        run(CreateTask("Slides", block = WorkBlock(date = "2026-12-16", time = "09:00")))
        assertEquals(listOf<String?>("template", "goal"), open())
        json(store.addFromTemplate("""{"id":"placement-preparation","start":"2026-12-16","key":"00000000-0000-4000-8000-000000000000"}""")).let { assertTrue(it.flag("ok"), "$it") }
        run(Undo)
        assertEquals(listOf<String?>("template", "goal"), open())
        run(Redo)
        assertEquals(listOf<String?>("goal"), open())
        restart()
        assertEquals(listOf<String?>("tracker"), steps().filter { it.flag("dismissed") }.map { it.text("id") })
    }

    @Test fun lockedPrivateWorkIsNotAFirstStep() = scenario {
        unlock(true)
        run(CreateTask("Diary", run(CreateList("Personal", isPrivate = true))))
        assertFalse("task" in open())
        unlock(false)
        assertTrue("task" in open())
    }
}
