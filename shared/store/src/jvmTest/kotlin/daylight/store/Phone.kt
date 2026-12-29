package daylight.store

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import daylight.core.*
import daylight.db.DaylightDatabase
import kotlinx.datetime.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import kotlin.test.*

/** A store on a phone whose clock, zone and time since start can change. Tuesday 15 December 2026, 10:00 in Kolkata. */
internal class Phone(val db: DaylightDatabase) {
    var now = Instant.parse("2026-12-15T04:30:00Z")
    var zone = TimeZone.of("Asia/Kolkata")
    var up: Uptime? = Uptime("first", 5_000_000)
    var store = open()
    private fun open() = DaylightStore(db, Environment({ now }, { zone }, systemFirstWeekday = { 2 }, uptime = { up }))

    fun restart() { store = open() }
    /** Time goes by, with the phone on. */
    fun pass(minutes: Int, seconds: Int = 0, millis: Int = 0) {
        val ms = (minutes * 60 + seconds) * 1000L + millis
        now = Instant.fromEpochMilliseconds(now.toEpochMilliseconds() + ms)
        up = up?.let { it.copy(ms = it.ms + ms) }
    }
    /** Switched off for [minutes], then started again. */
    fun reboot(minutes: Int) { pass(minutes); up = Uptime("after $now", 20_000); restart() }
    fun setClock(day: Int, hour: Int, minute: Int = 0) { now = LocalDateTime(2026, 12, day, hour, minute).toInstant(zone) }

    fun ok(answer: String): JsonObject = json(answer).also { assertEquals("true", it["ok"].toString(), answer) }
    fun refused(answer: String): String = json(answer).also { assertEquals("false", it["ok"].toString(), answer) }.text("error")!!
    fun run(command: Command) = ok(store.execute(codec.encodeToString(command))).text("id").orEmpty()
    fun change(answer: String): Long = ok(answer).getValue("change").jsonPrimitive.long
    fun snapshot(): Snapshot = codec.decodeFromString(store.snapshot())
    fun task(id: String) = snapshot().tasks.single { it.id == id }
    fun unlock(value: Boolean) = store.setUnlocked(value)
    fun rows(prefix: String) = store.readRows().filterKeys { it.startsWith(prefix) }
    fun progress(request: ProgressRequest = ProgressRequest()): ProgressView =
        codec.decodeFromJsonElement(ok(store.progress(codec.encodeToString(request))).getValue("progress"))
}

internal fun json(text: String) = codec.parseToJsonElement(text).jsonObject
internal fun JsonObject.text(key: String) = get(key)?.jsonPrimitive?.contentOrNull
internal inline fun <reified T> JsonObject.read(key: String): T = codec.decodeFromJsonElement(getValue(key))

internal fun onPhone(test: Phone.() -> Unit) {
    val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    try {
        DaylightDatabase.Schema.create(driver)
        Phone(DaylightDatabase(driver)).test()
    } finally { driver.close() }
}

/** The same on a library that began as [version], with these rows in it. */
internal fun onUpgradedPhone(version: Long, rows: Map<String, String>, test: Phone.() -> Unit) {
    val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
    try {
        driver.execute(null, "CREATE TABLE entity (key TEXT NOT NULL PRIMARY KEY, payload TEXT NOT NULL)", 0)
        DaylightDatabase.Schema.migrate(driver, 1, version)
        for ((key, value) in rows) driver.execute(null, "INSERT INTO entity VALUES (?, ?)", 2) { bindString(0, key); bindString(1, value) }
        DaylightDatabase.Schema.migrate(driver, version, DaylightDatabase.Schema.version)
        Phone(DaylightDatabase(driver)).test()
    } finally { driver.close() }
}
