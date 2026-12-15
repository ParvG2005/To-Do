package daylight.store

import app.cash.sqldelight.driver.native.NativeSqliteDriver
import daylight.db.DaylightDatabase
import daylight.core.Environment
import platform.Foundation.NSCalendar

/** The caller supplies the full database path in its App Group container. */
fun openStore(path: String): DaylightStore {
    val directory = path.substringBeforeLast('/', "")
    val driver = NativeSqliteDriver(
        schema = DaylightDatabase.Schema,
        name = path.substringAfterLast('/'),
        onConfiguration = { config ->
            if (directory.isEmpty()) config else config.copy(
                extendedConfig = config.extendedConfig.copy(basePath = directory)
            )
        }
    )
    return DaylightStore(DaylightDatabase(driver), Environment(systemFirstWeekday = { NSCalendar.currentCalendar.firstWeekday.toInt() }))
}
