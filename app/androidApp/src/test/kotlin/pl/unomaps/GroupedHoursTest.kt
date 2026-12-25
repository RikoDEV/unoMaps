package pl.unomaps

import java.time.DayOfWeek.FRIDAY
import java.time.DayOfWeek.MONDAY
import java.time.DayOfWeek.SATURDAY
import java.time.DayOfWeek.SUNDAY
import org.junit.Assert.assertEquals
import org.junit.Test

class GroupedHoursTest {
    @Test
    fun daysAlikeAreSaidTogether() {
        assertEquals(
            listOf(Days(MONDAY, FRIDAY, "08:00–18:00"), Days(SATURDAY, SATURDAY, "10:00–14:00"), Days(SUNDAY, SUNDAY, "")),
            grouped(week("Mo-Fr 08:00-18:00; Sa 10:00-14:00")!!),
        )
        assertEquals(listOf(Days(MONDAY, SUNDAY, "00:00–24:00")), grouped(week("24/7")!!))
    }
}
