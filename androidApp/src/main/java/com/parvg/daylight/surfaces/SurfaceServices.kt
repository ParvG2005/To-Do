package com.parvg.daylight.surfaces

import android.content.Context
import android.widget.Toast
import androidx.work.*
import com.parvg.daylight.R
import com.parvg.daylight.alerts.DaylightAlerts
import daylight.core.*
import daylight.store.DaylightStore
import daylight.store.androidSnapshot
import daylight.store.openLockedStore
import daylight.store.openStore
import java.io.File
import java.time.Clock
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*

internal data class SurfaceEnvironment(
    val clock: () -> Clock = { Clock.systemDefaultZone() },
    val health: (Context) -> HealthGateway? = ::platformHealth,
)

internal fun DaylightStore.command(command: Command): JsonObject =
    codec.parseToJsonElement(execute(codec.encodeToString<Command>(command))).jsonObject

internal val JsonObject.succeeded get() = get("ok")?.jsonPrimitive?.booleanOrNull == true
internal val JsonObject.resultId get() = get("id")?.jsonPrimitive?.contentOrNull

internal fun DaylightStore.readSnapshot() = androidSnapshot()

/** Consent stays local to this install. A restored database cannot reactivate a health connection. */
internal object HealthConsent {
    private fun directory(context: Context) = File(context.noBackupFilesDir, "health-links")
    private fun file(context: Context, id: String) =
        File(directory(context), java.util.UUID.nameUUIDFromBytes(id.toByteArray()).toString())

    @Synchronized fun has(context: Context, id: String, direction: Char): Boolean {
        val file = file(context, id)
        return file.isFile && direction in file.readText()
    }

    @Synchronized fun set(context: Context, id: String, read: Boolean, write: Boolean) {
        if (id.isBlank()) return
        val flag = file(context, id)
        if (!read && !write) { flag.delete(); return }
        directory(context).mkdirs()
        flag.writeText((if (read) "r" else "") + (if (write) "w" else ""))
    }

    @Synchronized fun reset(context: Context) { directory(context).deleteRecursively() }
}

internal inline fun <T> safely(block: () -> T): T? = try {
    block()
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    // A missing provider, revoked permission or removed widget must not break the planner.
    null
}

object SurfaceServices {
    internal var environment = SurfaceEnvironment()
    internal val imports = MutableStateFlow<Map<String, Boolean>>(emptyMap())
    private val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val healthLock = Mutex()
    private const val HEALTH_WORK = "Daylight.HealthConnect"
    private var resetGeneration = java.util.concurrent.atomic.AtomicLong()

    fun afterCommit(context: Context, command: Command? = null, resultId: String? = null) {
        val app = context.applicationContext
        io.launch { safely { updateWidgets(app) } }
        val generation = resetGeneration.get()
        if (command is SaveTracker || command is LogEntry) io.launch {
            safely {
                if (generation != resetGeneration.get()) return@safely
                when (command) {
                    is SaveTracker -> {
                        val t = command.tracker
                        val id = resultId ?: t.id
                        val new = t.id.isBlank()
                        HealthConsent.set(app, id,
                            t.healthRead && (new || HealthConsent.has(app, id, 'r')),
                            t.healthWrite && (new || HealthConsent.has(app, id, 'w')))
                        if (!t.healthRead) imports.update { it - id }
                        sync(app, false)
                    }
                    is LogEntry -> writeManual(app, resultId ?: command.id ?: return@safely)
                    else -> Unit
                }
            }
        }
    }

    fun onForeground(context: Context) {
        val app = context.applicationContext
        io.launch { safely { updateWidgets(app) } }
        io.launch { safely { sync(app, false) } }
        io.launch { safely { publishWidgetPreviews(app) } }
    }

    /** Imported links cannot inherit the previous library’s grants, even when tracker IDs coincide. */
    suspend fun replaceLibrary(context: Context, replace: () -> Unit) = healthLock.withLock {
        replace()
        resetAccess(context)
    }

    fun resetAccess(context: Context) {
        resetGeneration.incrementAndGet()
        HealthConsent.reset(context)
        imports.value = emptyMap()
        WorkManager.getInstance(context).cancelUniqueWork(HEALTH_WORK)
        afterCommit(context)
    }

    internal suspend fun writeManual(context: Context, id: String, locked: Boolean = false) {
        val data = (if (locked) openLockedStore(context) else openStore(context)).readSnapshot().tracking ?: return
        val e = data.entries.find { it.id == id && it.source == "manual" && it.deletedAt == null } ?: return
        val t = data.trackers.find { it.id == e.trackerId && it.healthWrite } ?: return
        if (!HealthConsent.has(context, t.id, 'w')) return
        val type = HealthType.forKind(t.starterKind) ?: return
        val gateway = environment.health(context) ?: return
        if (type.write !in gateway.access().granted) return
        val success = safely {
            val record = e.toHealthRecord(t) ?: return
            if (!HealthConsent.has(context, t.id, 'w')) return
            gateway.write(record)
            true
        }
        if (success != true) withContext(Dispatchers.Main) {
            Toast.makeText(context, R.string.surface_write_failed, Toast.LENGTH_LONG).show()
        }
    }

    internal suspend fun sync(context: Context, background: Boolean) = healthLock.withLock {
        val store = openLockedStore(context)
        val links = codec.parseToJsonElement(store.healthImports()).jsonArray.mapNotNull { element ->
            val row = element.jsonObject
            val id = row.getValue("id").jsonPrimitive.content
            val type = HealthType.forKind(row.getValue("kind").jsonPrimitive.content) ?: return@mapNotNull null
            if (!HealthConsent.has(context, id, 'r')) return@mapNotNull null
            HealthLink(id, type, row["through"]?.jsonPrimitive?.longOrNull)
        }
        val gateway = if (links.isEmpty()) null else environment.health(context)
        val access = gateway?.access()
        val work = WorkManager.getInstance(context)
        if (access == null || links.none { access.canRead(it.type, true) }) {
            work.cancelUniqueWork(HEALTH_WORK)
        } else if (!background) {
            work.enqueueUniquePeriodicWork(HEALTH_WORK, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<HealthImportWorker>(6, TimeUnit.HOURS)
                    .setInitialDelay(6, TimeUnit.HOURS).build())
        }
        if (gateway == null || access == null) return@withLock
        var changed = false
        for (link in links) {
            val loaded = safely {
                gateway.importRecords(link, environment.clock().instant(), access, background) { command ->
                    val ok = HealthConsent.has(context, link.id, 'r') && store.command(command).succeeded
                    if (ok) changed = true
                    ok
                }
            }
            if (loaded == true) imports.update { it + (link.id to (HISTORY in access.granted)) }
        }
        if (changed) {
            DaylightAlerts.refresh(context)
            updateWidgets(context)
        }
    }
}

class HealthImportWorker(context: Context, parameters: WorkerParameters) : CoroutineWorker(context, parameters) {
    override suspend fun doWork(): Result {
        val completed = safely { SurfaceServices.sync(applicationContext, true); true }
        return if (completed == true || runAttemptCount > 2) Result.success() else Result.retry()
    }
}
