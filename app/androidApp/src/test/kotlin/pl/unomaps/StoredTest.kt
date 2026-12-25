package pl.unomaps

import org.junit.Assert.assertEquals
import org.junit.Test

class StoredTest {
    private val a = Place("A", "Street 1", Point(52.0, 21.0), hours = "24/7", phone = "123")
    private val b = Place("B", "", Point(50.0, 19.9))

    @Test fun survivesSaving() {
        assertEquals(listOf(a, b), placesFromJson(placesToJson(listOf(a, b))))
        assertEquals(emptyList<Place>(), placesFromJson("not json"))
    }

    @Test fun recentIsNewestFirstWithoutRepeats() {
        assertEquals(listOf(a, b), remember(listOf(b, a), a, 5))
        assertEquals(listOf(a), remember(listOf(b), a, 1))
    }
}
