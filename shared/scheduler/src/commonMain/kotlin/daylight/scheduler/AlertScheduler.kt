package daylight.scheduler

import daylight.core.*
import daylight.store.DaylightStore
import kotlinx.datetime.*
import kotlinx.serialization.encodeToString

/** The adapter can apply changes asynchronously. Removals are always issued before adds. */
interface NotificationClient {
    fun pending(): List<Delivery>
    fun remove(ids: List<String>)
    fun add(request: Delivery)
}

class AlertQueue {
    fun reconcile(work: AlertWork, client: NotificationClient, zone: TimeZone, allowed: Boolean): AlertChanges {
        val pending = client.pending().associateBy { it.key }
        val ordered = work.candidates.asSequence().map { it.redacted() }.distinctBy { it.key }
            .sortedWith(compareBy<Delivery> { it.fireAt }.thenBy { it.key }).toList()
        val capacity = (60 - work.reserved).coerceAtLeast(0)
        val normal = ordered.filterNot { it.snoozed }
        val snoozes = ordered.filter { it.snoozed }
        // The four spare OS slots are available even if all 60 regular slots are in use.
        val desired = (snoozes.take(4) + (normal + snoozes.drop(4)).sortedBy { it.fireAt }.take(capacity))
            .associateBy { it.key }
        val target = if (allowed) desired else emptyMap()
        val remove = pending.keys.filter { it !in target }
        val add = target.values.filter { it != pending[it.key] }
        if (remove.isNotEmpty()) client.remove(remove)
        add.forEach(client::add)

        val beyond = ordered.filter { it.key !in desired }
        val coverage = beyond.firstOrNull()?.let {
            Instant.fromEpochMilliseconds(it.fireAt).toLocalDateTime(zone).date.minus(1, DateTimeUnit.DAY)
        } ?: if (normal.size >= capacity && capacity > 0) {
            normal.lastOrNull()?.let { Instant.fromEpochMilliseconds(it.fireAt).toLocalDateTime(zone).date }
        } else null
        return AlertChanges(work.revision, remove, add, target.size, work.reserved, coverage?.toString(),
            beyond.groupBy { it.ownerId }.mapValues { (_, values) -> values.map { it.alertId }.distinct() },
            work.banner, work.hasAlerts)
    }
}

private class RequestBatch(private val current: List<Delivery>) : NotificationClient {
    override fun pending() = current
    // The returned changes are applied by the native adapter after the outbox is durable.
    override fun remove(ids: List<String>) = Unit
    override fun add(request: Delivery) = Unit
}

/** One worker per store. The native adapter serializes prepare, device I/O and acknowledge. */
class AlertScheduler(private val store: DaylightStore) {
    fun prepare(pendingJson: String, allowed: Boolean): String {
        val pending = runCatching { codec.decodeFromString<List<Delivery>>(pendingJson) }.getOrDefault(emptyList())
        val changes = AlertQueue().reconcile(store.alertWork(), RequestBatch(pending), store.alertZone(), allowed)
        store.prepareChanges(changes)
        return codec.encodeToString(changes)
    }

    fun acknowledge(revision: Long, failuresJson: String): Boolean =
        store.acknowledgeChanges(revision, codec.decodeFromString<Map<String, String>>(failuresJson))

    fun respond(payload: String, action: String, authenticated: Boolean): Boolean =
        runCatching { store.respondToAlert(codec.decodeFromString<Delivery>(payload), action, authenticated) }
            .getOrDefault(false)
}
