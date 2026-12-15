package daylight.scheduler

import daylight.core.*
import kotlinx.datetime.*
import kotlin.test.*

class AlertQueueTest {
    private class LimitedDevice : NotificationClient {
        val requests = mutableMapOf<String, Delivery>()
        override fun pending() = requests.values.toList()
        override fun remove(ids: List<String>) { ids.forEach(requests::remove) }
        override fun add(request: Delivery) {
            require(request.key in requests || requests.size < 64)
            requests[request.key] = request
        }
    }
    private val zone = TimeZone.UTC
    private val queue = AlertQueue()
    private val device = LimitedDevice()
    private val items = (1..100).map {
        Delivery("owner$it", "occurrence$it", "a", Instant.parse("2027-01-01T00:00:00Z").toEpochMilliseconds() +
            (it - 1) * 86400000L, "Title $it", isPrivate = it == 1, category = if (it % 2 == 0) "task" else "quickLog")
    }

    @Test fun nearestSharedBudgetAndCoverage() {
        val work = AlertWork(candidates = items.reversed())
        val first = queue.reconcile(work, device, zone, true)
        assertEquals(60, device.requests.size)
        assertEquals("2027-03-01", first.coverage)
        assertEquals(40, first.beyond.size)
        assertEquals("Daylight reminder", device.requests.getValue(items.first().key).title)
        assertEquals(items.take(60).map { it.key }.toSet(), device.requests.keys)
        val second = queue.reconcile(work, device, zone, true)
        assertTrue(second.add.isEmpty() && second.remove.isEmpty())
        val afterEdit = queue.reconcile(work.copy(candidates = items.drop(10)), device, zone, true)
        assertEquals(10, afterEdit.remove.size)
        assertEquals(10, afterEdit.add.size)
        queue.reconcile(work, device, zone, false)
        assertTrue(device.requests.isEmpty())
    }

    @Test fun reservationsAndSnoozeHeadroom() {
        val snoozed = items.takeLast(4).map { it.copy(snoozed = true) }
        val work = AlertWork(candidates = items.take(70) + snoozed)
        queue.reconcile(work, device, zone, true)
        assertEquals(64, device.requests.size)
        queue.reconcile(work.copy(reserved = 2), device, zone, true)
        assertEquals(62, device.requests.size)
        assertTrue(snoozed.all { it.key in device.requests })
    }
}
