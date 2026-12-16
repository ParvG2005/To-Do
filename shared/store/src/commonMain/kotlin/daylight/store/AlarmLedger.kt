package daylight.store

import daylight.core.Delivery
import daylight.core.Environment
import kotlinx.datetime.Instant

/** Identity only. The device never needs to persist a title or other notification content. */
data class AlarmRow(val key: String, val fireAt: Long, val exact: Boolean, val requestCode: Int)

interface AlarmLedger {
    fun pending(): List<AlarmRow>
    fun record(row: AlarmRow)
    fun remove(row: AlarmRow)
    fun clear()
    fun deliveries(rows: List<AlarmRow>): List<Delivery>
    /** Called right after a request with no alarm row (Ready to start) has been posted. */
    fun posted(delivery: Delivery) {}
}

/** This table follows the physical alarms, independently of edits to the user's library. */
class SqlAlarmLedger(private val store: DaylightStore) : AlarmLedger {
    private val queries = store.db.notificationsQueries

    override fun pending() = queries.pendingAlarms { key, fireAt, exact, requestCode ->
        AlarmRow(key, fireAt, exact != 0L, requestCode.toInt())
    }.executeAsList()

    override fun record(row: AlarmRow) {
        queries.addAlarm(row.key, row.fireAt, if (row.exact) 1L else 0L, row.requestCode.toLong())
    }

    override fun remove(row: AlarmRow) { queries.removeAlarm(row.key, row.fireAt) }
    override fun clear() { queries.clearAlarms() }
    override fun posted(delivery: Delivery) = store.consumeReady(delivery)

    override fun deliveries(rows: List<AlarmRow>): List<Delivery> {
        if (rows.isEmpty()) return emptyList()
        return store.db.transactionWithResult {
            val state = State(store.readRows())
            val ledger = store.ledger()
            val env = store.env
            val zone = env.zone()
            // Planner filters out anything at or before "now". Evaluate immediately before
            // each instant so the applicable quiet hours, goal period and pauses are correct.
            rows.groupBy { it.fireAt }.flatMap { (fireAt, group) ->
                val keys = group.mapTo(mutableSetOf()) { it.key }
                val at = Environment({ Instant.fromEpochMilliseconds(fireAt - 1) }, { zone },
                    env.dateAt, env.systemFirstWeekday)
                state.taskDeliveries(at, ledger).candidates.filter {
                    it.fireAt == fireAt && it.key in keys && "${it.key}@$fireAt" !in ledger.processed
                }.distinctBy { it.key }
            }
        }
    }
}
