package daylight.store

import app.cash.sqldelight.driver.native.NativeSqliteDriver
import daylight.db.DaylightDatabase
import daylight.core.Environment
import daylight.core.Uptime
import kotlinx.cinterop.*
import platform.Foundation.NSCalendar
import platform.darwin.sysctlbyname
import platform.posix.CLOCK_MONOTONIC_RAW
import platform.posix.clock_gettime_nsec_np
import platform.posix.size_tVar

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
    env = Environment(systemFirstWeekday = { NSCalendar.currentCalendar.firstWeekday.toInt() }, uptime = ::phoneUptime),
    reserveWriter = {
        // SQLiter starts a deferred transaction. A later read-to-write upgrade can
        // fail immediately with SQLITE_BUSY even with a busy timeout. Acquire the
        // file's write lock first, without changing rows or notifying observers.
        driver.execute(null, "DELETE FROM entity WHERE 0", 0)
    }
)

/** This start of the phone, and the time since then with sleep included. Null when iOS doesn't say which start it is. */
@OptIn(ExperimentalForeignApi::class)
internal fun phoneUptime(): Uptime? = memScoped {
    val size = alloc<size_tVar>().apply { value = 64u }
    val name = allocArray<ByteVar>(64)
    if (sysctlbyname("kern.bootsessionuuid", name, size.ptr, null, 0u) != 0) return null
    val boot = name.toKString().ifEmpty { return null }
    Uptime(boot, (clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW.convert()) / 1_000_000u).toLong())
}
