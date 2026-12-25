package pl.unomaps

import java.time.LocalDate
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpeningHoursTest {
    // 2026-12-14 is a Monday.
    private fun at(day: Int, hour: Int, minute: Int = 0) = LocalDateTime.of(2026, 12, day, hour, minute)

    private val shop = "Mo-Fr 06:00-22:00; Sa 08:00-20:00; Su off"

    @Test fun weekdaysAndWeekend() {
        assertEquals(true, isOpen(shop, at(14, 6)))
        assertEquals(false, isOpen(shop, at(14, 22)))
        assertEquals(false, isOpen(shop, at(19, 7, 59)))
        assertEquals(true, isOpen(shop, at(19, 19)))
        assertEquals(false, isOpen(shop, at(20, 12)))
        assertEquals(true, isOpen("24/7", at(20, 3)))
    }

    @Test fun pastMidnightBelongsToTheDayItStarted() {
        val bar = "Fr,Sa 18:00-02:00"
        assertEquals(true, isOpen(bar, at(20, 1))) // Sunday, still Saturday's night
        assertEquals(false, isOpen(bar, at(20, 19)))
        assertEquals(false, isOpen(bar, at(14, 1))) // Monday, after a closed Sunday
    }

    @Test fun severalRangesSpacesAndOverrides() {
        assertEquals(false, isOpen("08:00-12:00, 13:00-17:00", at(14, 12, 30)))
        assertEquals(true, isOpen("Mo - Su 08:00-20:00; We off", at(15, 9)))
        assertEquals(false, isOpen("Mo - Su 08:00-20:00; We off", at(16, 9)))
    }

    @Test fun holidays() {
        // 2026-12-25 is a holiday on a Friday.
        assertEquals(null, isOpen(shop, at(25, 12)))
        assertEquals(false, isOpen("$shop; PH off", at(25, 12)))
        assertEquals(true, isOpen("$shop; PH 10:00-14:00", at(25, 12)))
        assertTrue(isPolishHoliday(LocalDate.of(2027, 3, 29))) // Easter Monday
        assertTrue(isPolishHoliday(LocalDate.of(2027, 5, 27))) // Corpus Christi
        assertFalse(isPolishHoliday(LocalDate.of(2027, 3, 30)))
    }

    @Test fun anythingUnfamiliarIsUnknown() {
        for (text in listOf(
            "sunrise-sunset", "Mo-Fr 08:00+", "Apr-Oct 10:00-18:00", "\"by appointment\"",
            "Mo-Fr 08:00-16:00, Sa 10:00-14:00", "Mo[1] 10:00-12:00", "yes", "", "Mo-Fr 25:00-26:00",
        )) {
            assertEquals(text, null, isOpen(text, at(14, 9)))
        }
    }
}
