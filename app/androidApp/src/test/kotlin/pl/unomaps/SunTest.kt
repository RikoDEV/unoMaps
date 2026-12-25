package pl.unomaps

import java.time.Instant
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SunTest {
    private val warsaw = Point(52.23, 21.01)

    private fun night(time: String) = isNight(Instant.parse(time), warsaw)

    @Test fun winterAndSummerInWarsaw() {
        // Sunrise and sunset there are about 06:40 and 14:23 UTC in mid December, 02:15 and 19:00 in late June.
        assertTrue(night("2026-12-14T06:20:00Z"))
        assertFalse(night("2026-12-14T07:00:00Z"))
        assertFalse(night("2026-12-14T14:05:00Z"))
        assertTrue(night("2026-12-14T14:45:00Z"))
        assertTrue(night("2026-06-21T01:50:00Z"))
        assertFalse(night("2026-06-21T02:35:00Z"))
        assertFalse(night("2026-06-21T18:40:00Z"))
        assertTrue(night("2026-06-21T19:20:00Z"))
    }
}
