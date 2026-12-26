package pl.unomaps

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DrivePermissionsTest {
    @Test
    fun asksOnlyForWhatIsMissing() {
        assertTrue(askNow(missing = true, refused = 0, now = 1_000))
        assertFalse(askNow(missing = false, refused = 0, now = 1_000))
    }

    @Test
    fun notNowIsTakenForAWeek() {
        assertFalse(askNow(missing = true, refused = 1_000, now = 1_000))
        assertFalse(askNow(missing = true, refused = 1_000, now = 999 + ASK_AGAIN_AFTER))
        assertTrue(askNow(missing = true, refused = 1_000, now = 1_000 + ASK_AGAIN_AFTER))
        assertTrue(askNow(missing = true, refused = 1_000, now = 500))
    }
}
