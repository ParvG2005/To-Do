package daylight.store

import platform.posix.usleep
import kotlin.test.*

class PhoneUptimeTest {
    @Test fun itCountsOnWithinOneStart() {
        val first = assertNotNull(phoneUptime())
        usleep(20_000u)
        val later = assertNotNull(phoneUptime())
        assertEquals(first.boot, later.boot)
        assertTrue(later.ms - first.ms in 15..5_000, "$first $later")
    }
}
