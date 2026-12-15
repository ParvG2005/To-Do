package daylight.scheduler

import daylight.core.AlertWork
import daylight.core.Delivery
import daylight.store.AlarmLedger
import daylight.store.AlarmRow
import kotlinx.datetime.TimeZone
import kotlin.test.*

class AlarmReconcilerTest {
    private var now = 1_800_000_000_000L
    private val hour = 3_600_000L
    private var work = (1..100).map {
        Delivery("owner$it", "occ$it", "a", now + it * hour, "Title $it", isPrivate = it == 1, urgent = it == 1)
    }
    private val rows = mutableMapOf<String, AlarmRow>()
    private val actual = mutableMapOf<Int, AlarmRow>()
    private val posted = mutableListOf<Delivery>()
    private var cancelled = 0
    private var broken = false
    private val device = object : AlarmDevice {
        override fun exists(row: AlarmRow) = actual[row.requestCode] != null
        override fun cancel(row: AlarmRow) { actual.remove(row.requestCode); cancelled++ }
        override fun schedule(row: AlarmRow): Boolean {
            check(actual.put(row.requestCode, row) == null)
            return row.exact
        }
        override fun post(delivery: Delivery) {
            check(!broken)
            posted += delivery
        }
    }
    private val book = object : AlarmLedger {
        override fun pending() = rows.values.toList()
        override fun record(row: AlarmRow) { check(rows.put(row.key, row) == null) }
        override fun remove(row: AlarmRow) { rows.remove(row.key) }
        override fun clear() = rows.clear()
        override fun deliveries(rows: List<AlarmRow>) = rows.mapNotNull { row ->
            work.find { it.key == row.key && it.fireAt == row.fireAt }
        }
    }
    private fun sync(event: AlarmEvent = AlarmEvent.UPDATE, exact: Boolean = true, marker: Boolean = true,
                     allowed: Boolean = true): AlarmResult {
        val future = work.filter { it.fireAt > now }
        val result = AlarmReconciler(book, device).apply(AlertWork(candidates = future), TimeZone.UTC,
            now, allowed, exact, marker, event)
        if (!broken) {
            val expected = if (allowed) future.sortedBy { it.fireAt }.take(60) else emptyList()
            assertEquals(expected.map { it.key }.toSet(), rows.keys)
            assertEquals(rows.values.toSet(), actual.values.toSet())
            assertTrue(rows.values.all { it.exact == exact })
            assertEquals(expected.associate { it.key to it.fireAt }, rows.mapValues { it.value.fireAt })
        }
        return result
    }

    @Test fun systemTriggersAndClockChanges() {
        sync()
        for (event in listOf(AlarmEvent.BOOT, AlarmEvent.PACKAGE_REPLACED, AlarmEvent.TIME_ZONE, AlarmEvent.CLOCK)) {
            cancelled = 0
            if (event == AlarmEvent.BOOT) actual.clear()
            if (event == AlarmEvent.TIME_ZONE || event == AlarmEvent.CLOCK)
                work = work.map { it.copy(fireAt = it.fireAt + 54321) }
            assertTrue(sync(event).rebuilt)
            assertEquals(60, cancelled)
            assertFalse(sync().rebuilt)
        }
    }

    @Test fun exactRevocationHasNoBroadcastAndSecondInexactLaunchDoesNothing() {
        sync()
        actual.clear()
        now += hour
        assertTrue(sync(exact = false).rebuilt)
        assertEquals(1, posted.size)
        assertEquals("Daylight reminder", posted.single().title)
        assertTrue(posted.single().urgent)
        val second = sync(exact = false)
        assertFalse(second.rebuilt)
        assertTrue(second.changes.add.isEmpty() && second.changes.remove.isEmpty())
        assertTrue(sync(AlarmEvent.EXACT_ACCESS).rebuilt)
        assertEquals(1, posted.size)
    }

    @Test fun bootAndForceStopCatchUpOnlyOpenRecentAlertsOnce() {
        sync()
        actual.clear()
        now += hour
        assertTrue(sync(AlarmEvent.BOOT).rebuilt)
        assertEquals(1, posted.size)
        actual.clear()
        now += 26 * hour
        // Occurrence 2 expired, 3 is at the 24-hour boundary, 4 has since been completed.
        work = work.filterNot { it.ownerId == "owner4" }
        assertTrue(sync().rebuilt)
        assertEquals(listOf(1, 3) + (5..27).toList(), posted.map { it.ownerId.removePrefix("owner").toInt() })
        sync()
        assertEquals(posted.distinctBy { it.key }, posted)
    }

    @Test fun deviceRestoreSkipsCatchupAndRebuildsEvenIfSomeIntentsStillExist() {
        sync()
        now += 2 * hour
        assertTrue(sync(marker = false).rebuilt)
        assertTrue(posted.isEmpty())
        assertFalse(sync().rebuilt)
    }

    @Test fun deliveryThenDuplicateBroadcastAndPermissionLoss() {
        val before = sync()
        now += hour
        val after = sync()
        assertFalse(after.rebuilt)
        assertEquals(1, after.posted)
        assertFalse(work.first().key in rows)
        assertEquals(0, sync().posted)
        assertEquals(1, posted.size)
        assertEquals(1, after.changes.add.size)
        assertEquals(before.changes.scheduled, after.changes.scheduled)
        sync(allowed = false)
        assertTrue(rows.isEmpty())
        sync()
    }

    @Test fun cancellationRescheduleAndRequestCodeCollisions() {
        work = listOf("Aa", "BB").mapIndexed { index, id -> Delivery(id, id, "a", now + hour + index, id) }
        assertEquals(work.first().key.hashCode(), work.last().key.hashCode())
        sync()
        assertEquals(2, actual.size)
        work = work.map { it.copy(fireAt = it.fireAt + 1000) }
        val changed = sync()
        assertEquals(2, changed.changes.remove.size)
        assertEquals(2, changed.changes.add.size)
        assertTrue(sync().changes.add.isEmpty())
    }

    @Test fun failedPostRetriesFromTheLedger() {
        sync()
        now += hour
        broken = true
        assertTrue(sync().failures.isNotEmpty())
        broken = false
        assertEquals(1, sync().posted)
        assertEquals(0, sync().posted)
    }
}
