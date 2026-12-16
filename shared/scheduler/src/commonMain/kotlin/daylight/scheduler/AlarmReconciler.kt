package daylight.scheduler

import daylight.core.AlertChanges
import daylight.core.AlertWork
import daylight.core.Delivery
import daylight.store.AlarmLedger
import daylight.store.AlarmRow
import kotlinx.datetime.TimeZone

/** This interface deliberately has no way to enumerate the device's alarms. */
interface AlarmDevice {
    fun exists(row: AlarmRow): Boolean
    fun cancel(row: AlarmRow)
    /** The OS may revoke exact access between the permission check and set. Return actual mode. */
    fun schedule(row: AlarmRow): Boolean
    fun post(delivery: Delivery)
}

enum class AlarmEvent { UPDATE, BOOT, PACKAGE_REPLACED, TIME_ZONE, CLOCK, EXACT_ACCESS }
data class AlarmResult(val changes: AlertChanges, val rebuilt: Boolean,
                       val failures: Map<String, String>, val posted: Int)

class AlarmReconciler(private val ledger: AlarmLedger, private val device: AlarmDevice) {
    fun apply(
        work: AlertWork, zone: TimeZone, now: Long, allowed: Boolean, exact: Boolean,
        hasMarker: Boolean, event: AlarmEvent = AlarmEvent.UPDATE, prepare: (AlertChanges) -> Unit = {}
    ): AlarmResult {
        val previous = ledger.pending()
        val restored = previous.isNotEmpty() && !hasMarker
        val rebuild = restored || event != AlarmEvent.UPDATE ||
            previous.any { it.exact != exact || !device.exists(it) }
        // Include late inexact alarms on any wake-up. A subsequent broadcast cannot
        // fire them twice because it, too, consults the authoritative ledger.
        val due = if (restored || !allowed) emptyList() else
            previous.filter { it.fireAt in now - 86_400_000L..now }
        val missed = ledger.deliveries(due)
        val kept = if (rebuild) emptyMap() else previous.filter { it.fireAt > now }.associateBy { it.key }
        val desired = mutableListOf<Delivery>()
        val client = object : NotificationClient {
            // Materialise pending identities with current content. Only identity and
            // time matter to the OS. Titles are always resolved at delivery time.
            override fun pending() = work.candidates.filter { kept[it.key]?.fireAt == it.fireAt }
                .map { it.redacted() }.also { desired.addAll(it) }
            override fun add(request: Delivery) { desired.add(request) }
            override fun remove(ids: List<String>) { desired.removeAll { it.key in ids } }
        }
        val plan = AlertQueue().reconcile(work, client, zone, allowed)
        val targets = desired.associate { it.key to it.fireAt }
        val remove = previous.filter { rebuild || targets[it.key] != it.fireAt }
        val changes = plan.copy(remove = remove.map { it.key })
        prepare(changes)
        val failures = mutableMapOf<String, String>()
        // 04 ledger lifecycle: a fired alarm's row is deleted only after its notification is posted.
        // Post first, so a process death in between re-posts it (same tag, replaced in place) on the
        // next pass instead of losing it. A row whose post failed stays in the ledger for retry.
        var posted = 0
        for (item in (missed + plan.add.filter { it.fireAt <= now }).distinctBy { it.key }) {
            try {
                device.post(item.redacted())
                posted++
            } catch (_: Exception) {
                failures[item.key] = "Unable to post alert"
                continue
            }
            // Ready-to-start requests have no alarm row; consume them now rather than on the
            // revision-checked acknowledgement, which a racing edit can reject.
            if (item.ready) runCatching { ledger.posted(item) }
        }
        for (row in remove) {
            if (row.key in failures) continue
            try {
                device.cancel(row)
                if (!rebuild) ledger.remove(row)
            } catch (_: Exception) { failures[row.key] = "Unable to cancel alert" }
        }
        if (rebuild) {
            if (failures.isEmpty()) ledger.clear()
            else remove.filterNot { it.key in failures }.forEach(ledger::remove)
        }
        val used = ledger.pending().mapTo(mutableSetOf()) { it.requestCode }
        for (delivery in plan.add) {
            if (delivery.fireAt <= now || delivery.key in failures) continue
            var code = delivery.key.hashCode() and Int.MAX_VALUE
            while (!used.add(code)) code = (code + 1) and Int.MAX_VALUE
            val row = AlarmRow(delivery.key, delivery.fireAt, exact, code)
            try {
                val actual = device.schedule(row)
                ledger.record(row.copy(exact = actual))
            } catch (_: Exception) {
                runCatching { device.cancel(row) }
                failures[row.key] = "Unable to schedule alert"
            }
        }
        return AlarmResult(changes, rebuild, failures, posted)
    }
}
