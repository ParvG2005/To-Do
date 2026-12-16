package daylight.store

import app.cash.sqldelight.driver.native.NativeSqliteDriver
import daylight.db.DaylightDatabase
import daylight.core.Environment
import platform.Foundation.NSCalendar

/** The caller supplies the full database path in its App Group container. */
fun openStore(path: String): DaylightStore = storeFor(fileDriver(path))

internal fun fileDriver(path: String): NativeSqliteDriver {
    val directory = path.substringBeforeLast('/', "")
    return NativeSqliteDriver(
        schema = DaylightDatabase.Schema,
        name = path.substringAfterLast('/'),
        onConfiguration = { config ->
            config.copy(
                extendedConfig = config.extendedConfig.copy(
                    basePath = directory.ifEmpty { config.extendedConfig.basePath },
                    busyTimeout = 200
                )
            )
        }
    )
}

internal fun storeFor(driver: NativeSqliteDriver): DaylightStore = DaylightStore(
    db = DaylightDatabase(driver),
    env = Environment(systemFirstWeekday = { NSCalendar.currentCalendar.firstWeekday.toInt() }),
    reserveWriter = {
        // SQLiter starts a deferred transaction. A later read-to-write upgrade can
        // fail immediately with SQLITE_BUSY even with a busy timeout. Acquire the
        // file's write lock first, without changing rows or notifying observers.
        driver.execute(null, "DELETE FROM entity WHERE 0", 0)
    }
)
