package daylight.store

import android.content.Context
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import android.os.SystemClock
import android.provider.Settings
import daylight.core.Environment
import daylight.core.Uptime
import daylight.db.DaylightDatabase
import java.util.Calendar
import java.util.concurrent.atomic.AtomicReference
import app.cash.sqldelight.Query

// Decoding an entire library for each date or tab change costs more than the
// calendar calculation. Share decoded input only until the next committed write.
// A fresh token on every invalidation prevents a concurrent read publishing stale
// data even if the cache was empty when the write committed.
internal class AndroidProjection(database: DaylightDatabase) : () -> State {
    private class Version(val state: State? = null)
    private val latest = AtomicReference(Version())
    private val query = database.recordsQueries.allRecords()

    init {
        query.addListener(Query.Listener { latest.set(Version()) })
    }

    override fun invoke(): State {
        val version = latest.get()
        version.state?.let { return it }
        val state = State(query.executeAsList().associate { it.key to it.payload })
        latest.compareAndSet(version, Version(state))
        return state
    }
}

/** The largest row that can be read. One change is one row, so deleting a list of thousands of tasks passes Android's own
 * 2 MB, and then no Undo worked any more. Memory is only taken as far as a row needs it. */
private const val WINDOW = 64L * 1024 * 1024

// Both facades use the same driver so writes in a widget invalidate foreground queries.
// Do not open this database from a direct-boot-aware component.
private class AndroidStores(context: Context) {
    private val database = DaylightDatabase(AndroidSqliteDriver(DaylightDatabase.Schema, context, "daylight.db", windowSizeBytes = WINDOW))
    private val environment = Environment(systemFirstWeekday = { Calendar.getInstance().firstDayOfWeek }, uptime = {
        // Without a boot count two starts of the phone can't be told apart, so the clock has to do.
        runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT) }.getOrNull()
            ?.let { Uptime(it.toString(), SystemClock.elapsedRealtime()) }
    })
    val app by lazy { DaylightStore(database, environment, projectionSource = AndroidProjection(database)) }
    val locked by lazy { DaylightStore(database, environment, permanentlyLocked = true) }
}

private var instance: AndroidStores? = null

@Synchronized private fun stores(context: Context): AndroidStores {
    val app = context.applicationContext
    require(!app.isDeviceProtectedStorage) { "Daylight requires credential-encrypted storage" }
    return instance ?: AndroidStores(app).also { instance = it }
}

fun openStore(context: Context): DaylightStore = stores(context).app
fun openLockedStore(context: Context): DaylightStore = stores(context).locked

/** An independent in-memory SQLite database for fixed-clock Android snapshot tests. */
@androidx.annotation.VisibleForTesting
fun openTestStore(context: Context, env: Environment): DaylightStore {
    val driver = AndroidSqliteDriver(DaylightDatabase.Schema, context.applicationContext, null, windowSizeBytes = WINDOW)
    return DaylightStore(DaylightDatabase(driver), env)
}

// Android can consume the same privacy-filtered projection directly. The Swift bridge
// still uses the serialized transport. Neither facade exposes raw database records.
fun DaylightStore.androidSnapshot() = snapshotValue()
fun DaylightStore.androidPlan(start: String, end: String, listId: String?, tag: String?) =
    planValue(start, end, listId, tag)
fun DaylightStore.androidFocus() = focusValue()
fun DaylightStore.androidChanges() = invalidations()
